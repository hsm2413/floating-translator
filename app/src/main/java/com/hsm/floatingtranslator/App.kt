package com.hsm.floatingtranslator

import android.app.Application
import android.annotation.SuppressLint
import android.content.Context
import android.util.Log

/**
 * 처리되지 않은 예외가 났을 때 **마지막 오류 한 건을 남겨 두는 기록기**.
 *
 * 이 앱은 접근성 서비스(플로팅 오버레이)와 설정 화면이 한 프로세스를 쓰기 때문에, 어느 한
 * 곳에서 예외가 새어 나가면 앱 전체가 꺼집니다. 꺼진 뒤에는 원인을 알 방법이 없어서
 * (로그캣을 볼 수 없는 사용자 기기), 마지막 예외의 이름·메시지·발생 위치 상위 몇 줄을
 * 설정 화면에 보여 줍니다. 사용자가 그 화면을 캡처해 보내면 다음 수정에 바로 쓸 수 있습니다.
 *
 * 여기서 예외를 **삼키지는 않습니다**(원래 처리기로 그대로 넘깁니다). 예외를 삼키면 메인
 * 스레드가 이미 풀려 버려 앱이 멈춘 채로 남기 때문입니다.
 */
object CrashRecorder {

    private const val TAG = "CrashRecorder"
    private const val PREFS = "floating_translator_crash"
    private const val KEY_LAST = "last_crash"
    private const val KEY_SHOWN = "last_crash_shown"

    /** 기록으로 남길 최대 길이(설정 화면에 보여 주기 좋은 정도). */
    private const val MAX_CHARS = 600

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { record(app, thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** 마지막으로 기록된 오류(없으면 null). */
    fun last(context: Context): String? =
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_LAST, null)
        }.getOrNull()

    /** 아직 한 번도 보여 주지 않은 오류(없으면 null). 같은 오류로 계속 방해하지 않습니다. */
    fun pending(context: Context): String? {
        val prefs = runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }.getOrNull() ?: return null
        val text = prefs.getString(KEY_LAST, null) ?: return null
        return if (prefs.getBoolean(KEY_SHOWN, false)) null else text
    }

    fun markShown(context: Context) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SHOWN, true)
                .apply()
        }
    }

    fun clear(context: Context) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_LAST)
                .remove(KEY_SHOWN)
                .apply()
        }
    }

    @SuppressLint("ApplySharedPref")
    private fun record(context: Context, thread: Thread, throwable: Throwable) {
        val text = buildString {
            append(throwable.javaClass.simpleName)
            throwable.message?.takeIf { it.isNotBlank() }?.let { append(": ").append(it) }
            append(" (").append(thread.name).append(")")
            throwable.stackTrace.take(4).forEach { frame ->
                append('\n').append("  at ").append(frame.toString())
            }
        }.take(MAX_CHARS)

        Log.e(TAG, "처리되지 않은 오류 기록: $text")
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST, text)
            .putBoolean(KEY_SHOWN, false)
            .commit()
    }
}

/** 앱 프로세스가 시작될 때 오류 기록기를 붙입니다. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching { CrashRecorder.install(this) }
    }
}
