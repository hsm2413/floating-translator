package com.hsm.floatingtranslator.translation

import com.google.mlkit.common.MlKitException
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.hsm.floatingtranslator.util.FailureReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/** ML Kit 응답이 정해진 시간 안에 오지 않았을 때. 무한 로딩 대신 실패로 끝냅니다. */
class TranslationTimeoutException(message: String) : Exception(message)

/**
 * 번역·모델 실패를 화면에 보여 줄 한 줄로 만듭니다.
 * ML Kit 예외면 `errorCode` 를 함께 넘겨 "Google Play 서비스 내부 오류(13)" 처럼 원인을 좁힙니다.
 */
fun describeTranslationFailure(error: Throwable?): String =
    FailureReason.describe(error, (error as? MlKitException)?.errorCode)

/**
 * On-device translation with ML Kit (`com.google.mlkit:translate`).
 *
 * Translation models are downloaded per language and live on the device, so after the first
 * download the app translates offline. One [Translator] per language pair is cached because
 * creating one loads the model.
 *
 * v3.0.3 부터 모든 ML Kit 호출에 상한을 둡니다. v3.0.2 까지는 `translate()` 가 **블록마다**
 * `downloadModelIfNeeded(...).await()` 를 타임아웃 없이 기다려서, 모델 다운로드가 멈추면
 * 로딩이 영원히 돌았습니다. 이제 모델 준비는 한 번만(`downloadModel`, 또는 처음 번역할 때
 * 한 번) 하고, 블록 번역은 준비가 끝난 뒤에는 모델 IPC 없이 곧바로 번역합니다.
 */
class MlKitTranslationEngine : TranslationEngine {

    private val translators = HashMap<String, Translator>()
    private val remoteModelManager: RemoteModelManager by lazy { RemoteModelManager.getInstance() }

    /** 모델 준비까지 끝난 언어 쌍. 블록마다 다운로드 여부를 다시 묻지 않으려고 기억합니다. */
    private val preparedPairs = HashSet<String>()

    private fun translatorFor(sourceLanguage: String, targetLanguage: String): Translator =
        synchronized(translators) {
            translators.getOrPut("$sourceLanguage>$targetLanguage") {
                Translation.getClient(
                    TranslatorOptions.Builder()
                        .setSourceLanguage(sourceLanguage)
                        .setTargetLanguage(targetLanguage)
                        .build()
                )
            }
        }

    override suspend fun isModelDownloaded(sourceLanguage: String, targetLanguage: String): Boolean {
        return try {
            // 이 확인도 Play Services 호출이라 응답이 없을 수 있습니다.
            withTimeoutOrNull(MODEL_CHECK_TIMEOUT_MS) {
                val sourceReady = remoteModelManager
                    .isModelDownloaded(TranslateRemoteModel.Builder(sourceLanguage).build())
                    .await()
                val targetReady = if (targetLanguage == sourceLanguage) {
                    true
                } else {
                    remoteModelManager
                        .isModelDownloaded(TranslateRemoteModel.Builder(targetLanguage).build())
                        .await()
                }
                sourceReady && targetReady
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun downloadModel(sourceLanguage: String, targetLanguage: String): Result<Unit> =
        try {
            val completed = withTimeoutOrNull(PREPARE_TIMEOUT_MS) {
                translatorFor(sourceLanguage, targetLanguage)
                    .downloadModelIfNeeded(DownloadConditions.Builder().build())
                    .await()
                true
            }
            if (completed == true) {
                markPrepared(sourceLanguage, targetLanguage)
                Result.success(Unit)
            } else {
                Result.failure(
                    TranslationTimeoutException("번역 모델 준비가 ${PREPARE_TIMEOUT_MS}ms 안에 끝나지 않았습니다")
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    override suspend fun translate(
        text: String,
        sourceLanguage: String,
        targetLanguage: String
    ): Result<String> = try {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            Result.success("")
        } else {
            val input = if (trimmed.length > MAX_INPUT_CHARS) {
                trimmed.substring(0, MAX_INPUT_CHARS)
            } else {
                trimmed
            }
            val translator = translatorFor(sourceLanguage, targetLanguage)
            prepareOnceIfNeeded(translator, sourceLanguage, targetLanguage)?.let { error ->
                return Result.failure(error)
            }
            val translated = withTimeoutOrNull(TRANSLATE_TIMEOUT_MS) {
                translator.translate(input).await()
            }
            if (translated == null) {
                Result.failure(
                    TranslationTimeoutException("번역이 ${TRANSLATE_TIMEOUT_MS}ms 안에 끝나지 않았습니다")
                )
            } else {
                Result.success(translated)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /**
     * 이 언어 쌍의 모델을 아직 준비한 적이 없으면 **한 번만** 받아 둡니다.
     * 준비에 실패하면 그 원인을 돌려주고, 성공했으면 null 을 돌려줍니다.
     *
     * (서비스는 `downloadModel` 로 먼저 준비하므로 보통은 여기서 아무 일도 하지 않습니다.
     *  다른 호출자가 준비 없이 `translate` 를 부르는 경우를 위한 안전장치입니다.)
     */
    private suspend fun prepareOnceIfNeeded(
        translator: Translator,
        sourceLanguage: String,
        targetLanguage: String
    ): Exception? {
        if (isPrepared(sourceLanguage, targetLanguage)) return null
        val completed = withTimeoutOrNull(PREPARE_TIMEOUT_MS) {
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
            true
        }
        return if (completed == true) {
            markPrepared(sourceLanguage, targetLanguage)
            null
        } else {
            TranslationTimeoutException("번역 모델 준비가 ${PREPARE_TIMEOUT_MS}ms 안에 끝나지 않았습니다")
        }
    }

    private fun pairKey(sourceLanguage: String, targetLanguage: String) =
        "$sourceLanguage>$targetLanguage"

    private fun isPrepared(sourceLanguage: String, targetLanguage: String): Boolean =
        synchronized(preparedPairs) { pairKey(sourceLanguage, targetLanguage) in preparedPairs }

    private fun markPrepared(sourceLanguage: String, targetLanguage: String) {
        synchronized(preparedPairs) { preparedPairs.add(pairKey(sourceLanguage, targetLanguage)) }
    }

    override fun close() {
        synchronized(translators) {
            translators.values.forEach { runCatching { it.close() } }
            translators.clear()
        }
        synchronized(preparedPairs) { preparedPairs.clear() }
    }

    private companion object {
        /** ML Kit translate accepts limited input per call; keep well within it. */
        const val MAX_INPUT_CHARS = 4_500

        /** 모델이 있는지만 묻는 호출의 상한. */
        const val MODEL_CHECK_TIMEOUT_MS = 5_000L

        /** 모델 다운로드(첫 실행에서 약 30MB)를 기다리는 안전 상한. 호출자(서비스 20초·앱 25초)가 먼저 끊습니다. */
        const val PREPARE_TIMEOUT_MS = 30_000L

        /** 블록 하나 번역의 안전 상한. 서비스는 이보다 짧은 예산(5초)으로 감쌉니다. */
        const val TRANSLATE_TIMEOUT_MS = 15_000L
    }
}
