package com.hsm.floatingtranslator.translation

import android.util.Log
import com.hsm.floatingtranslator.translation.online.OnlineTranslationEngine
import kotlinx.coroutines.CancellationException

/**
 * 기기 안 모델이 있으면 ML Kit, 없으면 **기다리지 않고** 인터넷 번역 (v3.1.0).
 *
 * 제보: "언어 모델 다운로드도 안 되고, 번역 버튼을 누르면 로딩만 계속 된다. 인터넷 연결로
 * 바로 번역하는 방식으로 해 봐." — 모델이 없을 때 `downloadModelIfNeeded` 를 기다리는 구조가
 * 원인이었으므로, 이제 **모델 준비를 번역의 전제 조건에서 뺐습니다.**
 *
 * - 기기 안 모델이 이미 있으면(짧게 확인, 결과는 [OFFLINE_CACHE_MS] 동안 기억) ML Kit 으로
 *   번역합니다. 오프라인에서도 빠릅니다.
 * - 없으면 바로 온라인 번역으로 갑니다. 모델 다운로드는 사용자가 설정 화면에서 따로 누를 때만
 *   일어납니다.
 * - 고른 쪽이 실패하면 **다른 쪽으로 한 번 더** 시도합니다(모델이 깨졌거나, 인터넷이 잠깐
 *   끊긴 경우에도 화면이 비지 않게).
 */
class HybridTranslationEngine(
    private val offline: TranslationEngine = MlKitTranslationEngine(),
    private val online: TranslationEngine = OnlineTranslationEngine(),
    private val clock: () -> Long = { System.currentTimeMillis() }
) : TranslationEngine {

    @Volatile
    private var offlineKey: String? = null

    @Volatile
    private var offlineValue: Boolean = false

    @Volatile
    private var offlineCheckedAtMs: Long = 0L

    override suspend fun isModelDownloaded(sourceLanguage: String, targetLanguage: String): Boolean {
        val key = pairKey(sourceLanguage, targetLanguage)
        val now = clock()
        if (offlineKey == key && now - offlineCheckedAtMs in 0..OFFLINE_CACHE_MS) return offlineValue

        val ready = try {
            offline.isModelDownloaded(sourceLanguage, targetLanguage)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "기기 안 모델 확인 실패(온라인으로 진행): ${t.message}")
            false
        }
        rememberOffline(key, ready, now)
        return ready
    }

    override suspend fun downloadModel(
        sourceLanguage: String,
        targetLanguage: String
    ): Result<Unit> {
        val result = offline.downloadModel(sourceLanguage, targetLanguage)
        if (result.isSuccess) {
            rememberOffline(pairKey(sourceLanguage, targetLanguage), true, clock())
        }
        return result
    }

    override suspend fun translate(
        text: String,
        sourceLanguage: String,
        targetLanguage: String
    ): Result<String> = translateBatch(listOf(text), sourceLanguage, targetLanguage).firstOrNull()
        ?: Result.failure(IllegalStateException("번역하지 못했습니다"))

    override suspend fun translateBatch(
        texts: List<String>,
        sourceLanguage: String,
        targetLanguage: String,
        onChunk: (suspend (indices: List<Int>, results: List<Result<String>>) -> Unit)?
    ): List<Result<String>> {
        if (texts.isEmpty()) return emptyList()

        if (!isModelDownloaded(sourceLanguage, targetLanguage)) {
            // 모델이 없다고 확인됐으면 다운로드를 기다리지 않고 곧바로 온라인 번역.
            return online.translateBatch(texts, sourceLanguage, targetLanguage, onChunk)
        }

        val offlineResults = try {
            offline.translateBatch(texts, sourceLanguage, targetLanguage, onChunk)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "기기 안 번역 실패(온라인으로 다시 시도): ${t.message}")
            emptyList()
        }
        val failed = offlineResults.indices.filter {
            offlineResults.getOrNull(it)?.getOrNull()?.isNotBlank() != true
        }
        if (failed.isEmpty()) return offlineResults

        // 실패한 블록만 온라인으로 채웁니다.
        val onlineResults = try {
            online.translateBatch(failed.map { texts[it] }, sourceLanguage, targetLanguage)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "온라인 보완 번역 실패: ${t.message}")
            emptyList()
        }
        val merged = MutableList(texts.size) { index ->
            offlineResults.getOrNull(index) ?: Result.failure(IllegalStateException("번역하지 못했습니다"))
        }
        failed.forEachIndexed { slot, index ->
            onlineResults.getOrNull(slot)?.let { merged[index] = it }
        }
        // 보완된 블록만 화면에 알립니다(기기 안 성공분은 이미 콜백으로 전달됨).
        onChunk?.invoke(failed, failed.map { merged[it] })
        return merged
    }

    override fun close() {
        runCatching { offline.close() }
        runCatching { online.close() }
    }

    private fun pairKey(sourceLanguage: String, targetLanguage: String): String =
        "$sourceLanguage>$targetLanguage"

    private fun rememberOffline(key: String, value: Boolean, at: Long) {
        offlineKey = key
        offlineValue = value
        offlineCheckedAtMs = at
    }

    private companion object {
        const val TAG = "HybridTranslation"

        /** 모델 유무 확인 결과를 기억하는 시간. 그 사이 모델을 받으면 다음 확인에서 갱신됩니다. */
        const val OFFLINE_CACHE_MS = 60_000L
    }
}
