package com.hsm.floatingtranslator.util

/**
 * 스크린샷 OCR(`AccessibilityService.takeScreenshot`)의 호출 간격과 실패 후 물러서기를
 * 정하는 순수 로직. 안드로이드 API를 쓰지 않으므로 JVM에서 그대로 시험합니다.
 *
 * 왜 필요한가:
 * - Android 11+ 의 takeScreenshot 은 짧은 시간에 여러 번 부르면
 *   `ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT(3)` 로 거절합니다.
 * - 요청 한 번이 **화면 전체 ARGB_8888 비트맵**을 만듭니다(2340×1080 약 10MB,
 *   3200×2000 태블릿 약 25.6MB). 게임처럼 노드 글자가 없는 화면에서는 매번 OCR 로
 *   넘어가므로, 간격을 지키지 않으면 메모리 할당이 몰립니다.
 * - 실패한 요청을 곧바로 다시 던지면 같은 실패를 반복하며 CPU·배터리만 씁니다.
 *
 * 그래서 자동 읽기와 수동(동그라미 탭) 읽기 모두 최소 간격을 지키고, 실패하면
 * 2초 → 4초 → … → 30초로 물러섭니다. 성공하면 즉시 초기화합니다.
 */
class ScreenshotBudget(
    /** 자동 읽기(실시간)의 최소 스크린샷 간격. OCR 은 화면을 잠깐 가리므로 길게 둡니다. */
    private val autoMinIntervalMs: Long = 4_000L,
    /** 사용자가 직접 누른 경우의 최소 간격. 안드로이드 자체 제한(약 1초)보다 조금 길게. */
    private val manualMinIntervalMs: Long = 1_500L,
    /** 첫 실패 후 물러서는 시간(이후 두 배씩). */
    private val baseBackoffMs: Long = 2_000L,
    /** "너무 잦음"으로 거절당했을 때의 짧은 물러서기. */
    private val intervalShortBackoffMs: Long = 1_500L,
    /** 물러서기 상한. */
    private val maxBackoffMs: Long = 30_000L
) {

    private var lastAttemptAtMs = NEVER
    private var backoffUntilMs = NEVER
    private var failures = 0

    /** 연속 실패 횟수(로그·진단용). */
    val consecutiveFailures: Int get() = failures

    /** 지금 스크린샷을 찍어도 되는지. */
    fun shouldCapture(nowMs: Long, manual: Boolean): Boolean {
        if (nowMs < backoffUntilMs) return false
        if (lastAttemptAtMs == NEVER) return true
        val minInterval = if (manual) manualMinIntervalMs else autoMinIntervalMs
        return nowMs - lastAttemptAtMs >= minInterval
    }

    /** 스크린샷을 실제로 요청한 직후에 부릅니다. */
    fun recordAttempt(nowMs: Long) {
        lastAttemptAtMs = nowMs
    }

    /** 성공: 물러서기와 실패 횟수를 초기화합니다. */
    fun recordSuccess() {
        failures = 0
        backoffUntilMs = NEVER
    }

    /** 실패: 원인에 따라 다음 시도까지 기다릴 시간을 정합니다. */
    fun recordFailure(nowMs: Long, errorCode: Int) {
        if (errorCode == ERROR_INTERVAL_TIME_SHORT) {
            // 시스템이 "너무 자주"라고 거절한 것뿐이므로 실패 횟수는 늘리지 않습니다.
            backoffUntilMs = nowMs + intervalShortBackoffMs
            return
        }
        failures++
        val factor = 1L shl (failures - 1).coerceAtMost(6)
        backoffUntilMs = nowMs + (baseBackoffMs * factor).coerceAtMost(maxBackoffMs)
    }

    /** 다음 스크린샷이 가능한 시각(진단·로그용). */
    fun nextAllowedAtMs(): Long {
        if (lastAttemptAtMs == NEVER) return backoffUntilMs
        return maxOf(lastAttemptAtMs + autoMinIntervalMs, backoffUntilMs)
    }

    companion object {
        /** AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT */
        const val ERROR_INTERVAL_TIME_SHORT = 3

        private const val NEVER = Long.MIN_VALUE / 4
    }
}
