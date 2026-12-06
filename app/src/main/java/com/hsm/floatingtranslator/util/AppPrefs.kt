package com.hsm.floatingtranslator.util

import android.content.Context
import com.hsm.floatingtranslator.language.Languages

/**
 * Small SharedPreferences wrapper so the Activity and the accessibility service agree on settings.
 */
object AppPrefs {

    private const val FILE_NAME = "floating_translator_prefs"
    private const val KEY_SOURCE_LANGUAGE = "source_language"
    private const val KEY_FLOATING_VISIBLE = "floating_visible"
    private const val KEY_REALTIME_ENABLED = "realtime_enabled"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    /** ML Kit language tag of the language read from the screen. */
    fun getSourceLanguage(context: Context): String =
        prefs(context).getString(KEY_SOURCE_LANGUAGE, Languages.default.translateTag)
            ?: Languages.default.translateTag

    fun setSourceLanguage(context: Context, languageTag: String) {
        prefs(context).edit().putString(KEY_SOURCE_LANGUAGE, languageTag).apply()
    }

    /**
     * Whether the floating control should be on screen. On by default, so enabling the
     * accessibility service once is enough to see the control right away.
     */
    fun isFloatingVisible(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FLOATING_VISIBLE, true)

    fun setFloatingVisible(context: Context, visible: Boolean) {
        prefs(context).edit().putBoolean(KEY_FLOATING_VISIBLE, visible).apply()
    }

    /** Whether the screen is translated automatically as it changes. On by default. */
    fun isRealtimeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_REALTIME_ENABLED, true)

    fun setRealtimeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_REALTIME_ENABLED, enabled).apply()
    }
}
