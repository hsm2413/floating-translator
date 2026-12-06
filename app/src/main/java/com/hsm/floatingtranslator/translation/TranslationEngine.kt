package com.hsm.floatingtranslator.translation

/**
 * The single seam between the app and whatever performs translation.
 *
 * [MlKitTranslationEngine] is the default, fully on-device implementation. To use a cloud
 * service (OpenAI, Gemini, DeepL, …), implement this interface and install it with
 * [TranslationEngines.installFactory] before the Service is created — no other code changes
 * are needed.
 *
 * Language codes are ML Kit translate language tags ("en", "ja", "zh", …). A cloud engine can
 * map them to its own codes internally.
 */
interface TranslationEngine : AutoCloseable {

    /** True when every model needed to translate [sourceLanguage] into [targetLanguage] is available offline. */
    suspend fun isModelDownloaded(
        sourceLanguage: String,
        targetLanguage: String = DEFAULT_TARGET_LANGUAGE
    ): Boolean

    /** Prepare the models (download if needed). Safe to call when they are already available. */
    suspend fun downloadModel(
        sourceLanguage: String,
        targetLanguage: String = DEFAULT_TARGET_LANGUAGE
    ): Result<Unit>

    /** Translate [text]; returns the translated string or a failure carrying the cause. */
    suspend fun translate(
        text: String,
        sourceLanguage: String,
        targetLanguage: String = DEFAULT_TARGET_LANGUAGE
    ): Result<String>

    override fun close() = Unit

    companion object {
        /** Korean, the app's fixed output language. */
        const val DEFAULT_TARGET_LANGUAGE = "ko"
    }
}
