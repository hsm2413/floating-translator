package com.hsm.floatingtranslator.translation

import android.content.Context
import android.util.Log

/**
 * Builds the translation engine used by the app. Swap the implementation here (or call
 * [installFactory] from your own Application/Activity) to move to another provider.
 *
 * v3.1.0 부터 기본은 [HybridTranslationEngine] 입니다 — 기기 안 모델이 있으면 ML Kit,
 * 없으면 **다운로드를 기다리지 않고** 인터넷 번역으로 바로 처리합니다.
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
                .onFailure { Log.e(TAG, "Custom translation engine failed, falling back to hybrid", it) }
        }
        return HybridTranslationEngine()
    }
}
