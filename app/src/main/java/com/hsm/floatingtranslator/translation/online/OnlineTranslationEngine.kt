package com.hsm.floatingtranslator.translation.online

import android.util.Log
import com.hsm.floatingtranslator.translation.TranslationEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** 온라인 번역이 실패한 이유(사용자 화면에는 한 줄로 요약해 보여 줍니다). */
class OnlineTranslationException(
    message: String,
    cause: Throwable? = null,
    /** HTTP 상태 코드(응답을 받지 못했으면 null). */
    val statusCode: Int? = null
) : Exception(message, cause)

/** 번역 요청을 실제로 보내는 쪽. 테스트에서 가짜 구현으로 바꿔 끼웁니다. */
interface OnlineTranslateFetcher {
    suspend fun get(url: String): String
}

/**
 * `HttpURLConnection` 으로 구글 번역을 부릅니다.
 * 추가 라이브러리 없이 Android·JVM 표준 API 만 씁니다.
 */
class HttpTranslateFetcher(
    private val connectTimeoutMs: Int = 5_000,
    private val readTimeoutMs: Int = 8_000
) : OnlineTranslateFetcher {

    override suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            // 구글 번역 웹은 브라우저가 아닌 요청을 막는 경우가 있어 일반 앱 UA 를 밝힙니다.
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/json,text/plain,*/*")
            setRequestProperty("Accept-Language", "ko-KR,ko;q=0.9,en;q=0.8")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                val detail = runCatching {
                    connection.errorStream?.bufferedReader()?.use { it.readText().take(200) }
                }.getOrNull()
                throw OnlineTranslationException(
                    "온라인 번역 응답 오류(HTTP $code)" + if (detail.isNullOrBlank()) "" else ": $detail",
                    statusCode = code
                )
            }
            connection.inputStream.bufferedReader().use { it.readText() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OnlineTranslationException) {
            throw e
        } catch (e: Throwable) {
            throw OnlineTranslationException(
                "온라인 번역에 연결하지 못했습니다(${e.javaClass.simpleName}: ${e.message})",
                e
            )
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private companion object {
        /** 앱을 밝히는 일반적인 모바일 브라우저 UA. */
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}

/**
 * 인터넷으로 즉시 번역하는 엔진 (v3.1.0).
 *
 * 모델을 내려받지 않으므로 **첫 번역부터 기다림이 없습니다.** 여러 블록은 구분자로 묶어
 * 한 번에 보내고([GoogleTranslateProtocol.planChunks]), 구분자가 깨진 묶음만 블록별로 다시
 * 번역합니다. 요청 하나가 실패해도 그 묶음만 개별 폴백하므로 화면 전체가 비지 않습니다.
 */
class OnlineTranslationEngine(
    private val fetcher: OnlineTranslateFetcher = HttpTranslateFetcher(),
    private val maxBlocksPerRequest: Int = GoogleTranslateProtocol.DEFAULT_MAX_BLOCKS,
    private val maxCharsPerRequest: Int = GoogleTranslateProtocol.DEFAULT_MAX_CHARS,
    private val guard: OnlineRequestGuard = OnlineRequestGuard()
) : TranslationEngine {

    /** 온라인 번역은 내려받을 모델이 없습니다. */
    override suspend fun isModelDownloaded(sourceLanguage: String, targetLanguage: String): Boolean = true

    /** 내려받을 것이 없으므로 항상 성공입니다(설정 화면의 '모델' 표시용). */
    override suspend fun downloadModel(sourceLanguage: String, targetLanguage: String): Result<Unit> =
        Result.success(Unit)

    override suspend fun translate(
        text: String,
        sourceLanguage: String,
        targetLanguage: String
    ): Result<String> = translateBatch(listOf(text), sourceLanguage, targetLanguage).firstOrNull()
        ?: Result.failure(OnlineTranslationException("번역하지 못했습니다"))

    /**
     * 블록 여러 개를 가능한 한 적은 요청으로 번역합니다.
     *
     * @param onChunk 묶음 하나가 끝날 때마다 부릅니다(앞 묶음부터 화면에 그리기 위함).
     * @return [texts] 와 같은 순서·길이의 결과. 실패한 블록은 `Result.failure`.
     */
    override suspend fun translateBatch(
        texts: List<String>,
        sourceLanguage: String,
        targetLanguage: String,
        onChunk: (suspend (indices: List<Int>, results: List<Result<String>>) -> Unit)?
    ): List<Result<String>> = withContext(Dispatchers.IO) {
        if (texts.isEmpty()) return@withContext emptyList()

        val results = MutableList<Result<String>>(texts.size) {
            Result.failure(OnlineTranslationException("번역하지 못했습니다"))
        }

        for (chunk in GoogleTranslateProtocol.planChunks(
            texts,
            maxBlocks = maxBlocksPerRequest,
            maxChars = maxCharsPerRequest
        )) {
            // 서버가 자동 요청으로 거부한 직후에는 더 두드리지 않고 바로 실패로 돌려줍니다.
            if (guard.isBlocked()) {
                fillBlocked(chunk, results)
                continue
            }
            val chunkTexts = chunk.map { texts[it] }
            val grouped = requestBatch(chunkTexts, sourceLanguage, targetLanguage)
            if (grouped != null) {
                val chunkResults = chunk.mapIndexed { slot, _ -> Result.success(grouped[slot]) }
                chunk.forEachIndexed { slot, index -> results[index] = chunkResults[slot] }
                onChunk?.invoke(chunk, chunkResults)
                continue
            }
            if (guard.isBlocked()) {
                fillBlocked(chunk, results)
                continue
            }
            // 묶음 번역이 깨졌으면 그 묶음만 블록별로 다시 시도합니다.
            val fallback = chunk.map { requestSingle(texts[it], sourceLanguage, targetLanguage) }
            chunk.forEachIndexed { slot, index -> results[index] = fallback[slot] }
            onChunk?.invoke(chunk, fallback)
        }
        results
    }

    /** 거부 중인 동안의 묶음은 요청 없이 실패로 채웁니다. */
    private fun fillBlocked(chunk: List<Int>, results: MutableList<Result<String>>) {
        val seconds = (guard.remainingMs() / 1_000L).coerceAtLeast(1L)
        val error = OnlineTranslationException(
            "온라인 번역이 잠시 제한되었습니다(약 ${seconds}초 뒤 다시 시도)"
        )
        for (index in chunk) results[index] = Result.failure(error)
    }

    /** 묶음 번역. 구분자가 사라졌거나 응답이 깨졌으면 null(→ 개별 폴백). */
    private suspend fun requestBatch(
        texts: List<String>,
        sourceLanguage: String,
        targetLanguage: String
    ): List<String>? {
        val meaningful = texts.filter { it.isNotBlank() }
        if (meaningful.isEmpty()) return texts.map { "" }
        if (meaningful.size == 1) {
            val single = requestSingle(meaningful.first(), sourceLanguage, targetLanguage)
            return single.getOrNull()?.let { translated ->
                texts.map { if (it.isBlank()) "" else translated }
            }
        }

        val joined = GoogleTranslateProtocol.batchText(texts)
        val body = try {
            fetcher.get(url(joined, sourceLanguage, targetLanguage))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            noteFailure(e)
            Log.w(TAG, "묶음 번역 요청 실패: ${e.message}")
            return null
        }
        if (looksLikeAutomatedQueryBlock(body)) {
            guard.onBlocked()
            Log.w(TAG, "서버가 자동 요청으로 보고 거부했습니다(잠시 쉼)")
            return null
        }
        val translated = GoogleTranslateResponse.parse(body) ?: return null
        guard.onSuccess()
        val split = GoogleTranslateProtocol.splitBatch(translated, texts.size)
        if (split == null) {
            Log.w(TAG, "구분자가 유지되지 않아 개별 번역으로 넘어갑니다(블록 ${texts.size}개)")
        }
        return split
    }

    /** 블록 하나 번역. */
    private suspend fun requestSingle(
        text: String,
        sourceLanguage: String,
        targetLanguage: String
    ): Result<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Result.success("")
        return try {
            val body = fetcher.get(url(trimmed, sourceLanguage, targetLanguage))
            if (looksLikeAutomatedQueryBlock(body)) {
                guard.onBlocked()
                return Result.failure(
                    OnlineTranslationException("서버가 자동 요청으로 보고 거부했습니다")
                )
            }
            val translated = GoogleTranslateResponse.parse(body)
            if (translated.isNullOrBlank()) {
                Result.failure(OnlineTranslationException("온라인 번역 응답을 읽지 못했습니다"))
            } else {
                guard.onSuccess()
                Result.success(translated)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            noteFailure(e)
            Log.w(TAG, "온라인 번역 실패: ${e.message}")
            Result.failure(e)
        }
    }

    /** 거부(429·403)면 잠시 쉬도록 기록합니다. */
    private fun noteFailure(error: Throwable) {
        val code = (error as? OnlineTranslationException)?.statusCode
        if (code != null && isRateLimitedStatus(code)) guard.onBlocked()
    }

    private fun url(text: String, sourceLanguage: String, targetLanguage: String): String =
        GoogleTranslateProtocol.requestUrl(
            text = text,
            sourceLanguage = sourceLanguage,
            targetLanguage = targetLanguage
        )

    private companion object {
        const val TAG = "OnlineTranslation"
    }
}

/** 네트워크 오류인지(안내 문구를 '인터넷 연결 확인'으로 바꿀지) 판단합니다. */
fun isNetworkFailure(error: Throwable?): Boolean {
    var current = error
    var depth = 0
    while (current != null && depth < 6) {
        if (current is IOException) return true
        current = current.cause
        depth++
    }
    return false
}
