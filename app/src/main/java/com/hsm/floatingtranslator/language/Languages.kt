package com.hsm.floatingtranslator.language

import androidx.annotation.StringRes
import com.google.mlkit.nl.translate.TranslateLanguage
import com.hsm.floatingtranslator.R

/**
 * Script family that ML Kit's bundled text recognizers understand.
 * Translation supports many more languages than OCR, so only languages whose script
 * has a bundled recognizer are offered as translation sources.
 */
enum class OcrScript {
    LATIN,
    JAPANESE,
    CHINESE,
    KOREAN,
    DEVANAGARI
}

/**
 * A language the user can read from the screen.
 *
 * @param labelRes      Korean label shown in the UI
 * @param translateTag  ML Kit translate language code (also the ML Kit model name)
 * @param ocrScript     recognizer used to read this language
 */
data class LanguageOption(
    @StringRes val labelRes: Int,
    val translateTag: String,
    val ocrScript: OcrScript
)

object Languages {

    /** Languages offered in the source-language picker. English is the default. */
    val options: List<LanguageOption> = listOf(
        LanguageOption(R.string.lang_en, TranslateLanguage.ENGLISH, OcrScript.LATIN),
        LanguageOption(R.string.lang_ja, TranslateLanguage.JAPANESE, OcrScript.JAPANESE),
        LanguageOption(R.string.lang_zh, TranslateLanguage.CHINESE, OcrScript.CHINESE),
        LanguageOption(R.string.lang_es, TranslateLanguage.SPANISH, OcrScript.LATIN),
        LanguageOption(R.string.lang_fr, TranslateLanguage.FRENCH, OcrScript.LATIN),
        LanguageOption(R.string.lang_de, TranslateLanguage.GERMAN, OcrScript.LATIN),
        LanguageOption(R.string.lang_it, TranslateLanguage.ITALIAN, OcrScript.LATIN),
        LanguageOption(R.string.lang_pt, TranslateLanguage.PORTUGUESE, OcrScript.LATIN),
        LanguageOption(R.string.lang_vi, TranslateLanguage.VIETNAMESE, OcrScript.LATIN),
        LanguageOption(R.string.lang_id, TranslateLanguage.INDONESIAN, OcrScript.LATIN),
        LanguageOption(R.string.lang_tr, TranslateLanguage.TURKISH, OcrScript.LATIN),
        LanguageOption(R.string.lang_nl, TranslateLanguage.DUTCH, OcrScript.LATIN),
        LanguageOption(R.string.lang_pl, TranslateLanguage.POLISH, OcrScript.LATIN),
        LanguageOption(R.string.lang_hi, TranslateLanguage.HINDI, OcrScript.DEVANAGARI)
    )

    val default: LanguageOption = options.first()

    fun indexOfTag(tag: String?): Int {
        val index = options.indexOfFirst { it.translateTag == tag }
        return if (index >= 0) index else 0
    }

    fun optionForTag(tag: String?): LanguageOption = options[indexOfTag(tag)]
}
