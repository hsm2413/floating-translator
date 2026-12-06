package com.hsm.floatingtranslator.translation

import android.content.Context
import android.util.Log

/**
 * Builds the translation engine used by the app. Swap the implementation here (or call
 * [installFactory] from your own Application/Activity) to move to another provider.
 */
object TranslationEngines {

    private const val TAG = "TranslationEngines"

    @Volatile
    private var factory: ((Context) -> TranslationEngine)? = null

    fun installFactory(factory: ((Context) -> TranslationEngine)?) {
        this.factory = factory
    }

    fun create(context: Context): TranslationEngine {
        val custom = factory
        if (custom != null) {
            runCatching { return custom(context) }
                .onFailure { Log.e(TAG, "Custom translation engine failed, falling back to ML Kit", it) }
        }
        return MlKitTranslationEngine()
    }
}
