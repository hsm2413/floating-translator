package com.hsm.floatingtranslator.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 스크린샷 OCR 예산. "게임과 함께 쓰면 자주 튕긴다"의 메모리·간격 문제를 재현하는 규칙입니다.
 */
class ScreenshotBudgetTest {

    @Test
    fun firstCaptureIsAllowed() {
        val budget = ScreenshotBudget()
        assertTrue(budget.shouldCapture(nowMs = 0L, manual = false))
        assertTrue(budget.shouldCapture(nowMs = 0L, manual = true))
    }

    @Test
    fun automaticCaptureWaitsFourSeconds() {
        val budget = ScreenshotBudget()
        budget.recordAttempt(nowMs = 10_000L)
        assertFalse(budget.shouldCapture(nowMs = 11_000L, manual = false))
        assertFalse(budget.shouldCapture(nowMs = 13_999L, manual = false))
        assertTrue(budget.shouldCapture(nowMs = 14_000L, manual = false))
    }

    @Test
    fun manualCaptureUsesShorterInterval() {
        val budget = ScreenshotBudget()
        budget.recordAttempt(nowMs = 10_000L)
        // 자동은 아직 막혀 있어도, 사용자가 직접 누른 것은 1.5초 뒤부터 허용합니다.
        assertFalse(budget.shouldCapture(nowMs = 11_000L, manual = false))
        assertFalse(budget.shouldCapture(nowMs = 11_400L, manual = true))
        assertTrue(budget.shouldCapture(nowMs = 11_500L, manual = true))
    }

    @Test
    fun longIntervalIsNotShortenedByManualCapture() {
        val budget = ScreenshotBudget()
        budget.recordAttempt(nowMs = 0L)
        // 수동 캡처 뒤에도 자동 캡처는 자기 간격(4초)을 지켜야 합니다.
        assertTrue(budget.shouldCapture(nowMs = 1_500L, manual = true))
        budget.recordAttempt(nowMs = 1_500L)
        assertFalse(budget.shouldCapture(nowMs = 5_000L, manual = false))
        assertTrue(budget.shouldCapture(nowMs = 5_500L, manual = false))
    }

    @Test
    fun failureBacksOffExponentially() {
        val budget = ScreenshotBudget()
        budget.recordAttempt(nowMs = 0L)
        budget.recordFailure(nowMs = 0L, errorCode = 4) // 알 수 없는 실패

        assertEquals(1, budget.consecutiveFailures)
        assertFalse(budget.shouldCapture(nowMs = 1_999L, manual = true))
        assertTrue(budget.shouldCapture(nowMs = 2_000L, manual = true))

        budget.recordAttempt(nowMs = 2_000L)
        budget.recordFailure(nowMs = 2_000L, errorCode = 4)
        assertEquals(2, budget.consecutiveFailures)
        // 두 번째 실패는 4초 뒤까지 물러섭니다.
        assertFalse(budget.shouldCapture(nowMs = 5_999L, manual = true))
        assertTrue(budget.shouldCapture(nowMs = 6_000L, manual = true))
    }

    @Test
    fun failureBackoffStopsAtThirtySeconds() {
        val budget = ScreenshotBudget()
        var now = 0L
        repeat(12) {
            budget.recordAttempt(now)
            budget.recordFailure(now, errorCode = 4)
            now += 60_000L
        }
        assertEquals(12, budget.consecutiveFailures)
        // 상한(30초)을 넘겨 물러서지 않습니다.
        assertTrue(budget.shouldCapture(nowMs = now - 60_000L + 30_000L, manual = true))
    }

    @Test
    fun successResetsFailureHistory() {
        val budget = ScreenshotBudget()
        budget.recordAttempt(0L)
        budget.recordFailure(0L, errorCode = 4)
        budget.recordAttempt(5_000L)
        budget.recordSuccess()

        assertEquals(0, budget.consecutiveFailures)
        assertTrue(budget.shouldCapture(nowMs = 9_500L, manual = false))
    }

    @Test
    fun intervalTooShortIsNotCountedAsHardFailure() {
        val budget = ScreenshotBudget()
        budget.recordAttempt(0L)
        budget.recordFailure(0L, errorCode = ScreenshotBudget.ERROR_INTERVAL_TIME_SHORT)

        // 실패 횟수는 늘지 않고, 짧게(1.5초)만 물러섭니다.
        assertEquals(0, budget.consecutiveFailures)
        assertFalse(budget.shouldCapture(nowMs = 1_000L, manual = true))
        assertTrue(budget.shouldCapture(nowMs = 1_500L, manual = true))
    }
}
