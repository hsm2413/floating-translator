package com.hsm.floatingtranslator.translation

import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * On-device translation with ML Kit (`com.google.mlkit:translate`).
 *
 * Translation models are downloaded per language and live on the device, so after the first
 * download the app translates offline. One [Translator] per language pair is cached because
 * creating one loads the model.
 */
class MlKitTranslationEngine : TranslationEngine {

    private val translators = HashMap<String, Translator>()
    private val remoteModelManager: RemoteModelManager by lazy { RemoteModelManager.getInstance() }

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
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun downloadModel(sourceLanguage: String, targetLanguage: String): Result<Unit> =
        try {
            translatorFor(sourceLanguage, targetLanguage)
                .downloadModelIfNeeded(DownloadConditions.Builder().build())
                .await()
            Result.success(Unit)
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
            // No-op when the model is already on the device; downloads on first use otherwise.
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
            Result.success(translator.translate(input).await())
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    override fun close() {
        synchronized(translators) {
            translators.values.forEach { runCatching { it.close() } }
            translators.clear()
        }
    }

    private companion object {
        /** ML Kit translate accepts limited input per call; keep well within it. */
        const val MAX_INPUT_CHARS = 4_500
    }
}
