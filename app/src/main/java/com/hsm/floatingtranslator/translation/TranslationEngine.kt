package com.hsm.floatingtranslator.translation

/**
 * The single seam between the app and whatever performs translation.
 *
 * [HybridTranslationEngine] is what the app installs by default: it uses the on-device ML Kit
 * models when they are already downloaded and falls back to online translation
 * ([com.hsm.floatingtranslator.translation.online.OnlineTranslationEngine]) when they are not,
 * so a first run never waits for a model download.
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

    /**
     * Translate a whole screen at once (최대 90블록).
     *
     * 기본 구현은 [translate] 를 하나씩 불러 결과를 다 모은 뒤 한 번에 돌려준다. 온라인 엔진은 여러
     * 블록을 한 요청으로 묶어 왕복 횟수를 줄이고, 묶음이 끝날 때마다 [onChunk] 로 먼저 알린다
     * (화면이 한 번에 다 채워지길 기다리지 않고 앞부분부터 보이게).
     *
     * 결과는 [texts] 와 **같은 순서·길이**여야 하고, 실패한 블록은 `Result.failure` 로 남겨
     * 나머지 블록이 계속 그려지게 한다.
     *
     * @param onChunk (선택) 묶음 하나가 끝날 때마다 `(texts 안의 인덱스들, 그 결과들)` 로 부른다.
     */
    suspend fun translateBatch(
        texts: List<String>,
        sourceLanguage: String,
        targetLanguage: String = DEFAULT_TARGET_LANGUAGE,
        onChunk: (suspend (indices: List<Int>, results: List<Result<String>>) -> Unit)? = null
    ): List<Result<String>> {
        val results = texts.map { text -> translate(text, sourceLanguage, targetLanguage) }
        onChunk?.invoke(texts.indices.toList(), results)
        return results
    }

    override fun close() = Unit

    companion object {
        /** Korean, the app's fixed output language. */
        const val DEFAULT_TARGET_LANGUAGE = "ko"
    }
}
