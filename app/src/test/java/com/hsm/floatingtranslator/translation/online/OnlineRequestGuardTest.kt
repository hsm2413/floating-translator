package com.hsm.floatingtranslator.translation.online

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 서버가 자동 요청을 거부했을 때 **쉬는 규칙** 확인 (v3.1.0).
 *
 * 실시간 번역은 화면이 바뀔 때마다 요청을 보냅니다. 거부(429·403, "Sorry…" 페이지)를 본 뒤에도
 * 계속 두드리면 더 오래 막히므로, 한 번 쉬고 다시 시도하도록 만든 규칙입니다.
 */
class OnlineRequestGuardTest {

    @Test
    fun startsOpen() {
        val guard = OnlineRequestGuard(clock = { 0L }, cooldownMs = 60_000L)
        assertFalse(guard.isBlocked())
        assertEquals(0L, guard.remainingMs())
    }

    @Test
    fun aBlockClosesTheGateForTheCooldown() {
        var now = 1_000L
        val guard = OnlineRequestGuard(clock = { now }, cooldownMs = 60_000L)

        guard.onBlocked()
        assertTrue(guard.isBlocked())
        assertEquals(60_000L, guard.remainingMs())

        now += 59_000L
        assertTrue(guard.isBlocked())
        assertEquals(1_000L, guard.remainingMs())

        now += 1_000L
        assertFalse("쿨다운이 끝나면 다시 열립니다", guard.isBlocked())
    }

    @Test
    fun aSecondBlockNeverShortensTheWait() {
        var now = 0L
        val guard = OnlineRequestGuard(clock = { now }, cooldownMs = 60_000L)

        guard.onBlocked()
        now += 10_000L
        guard.onBlocked()
        assertEquals("이미 막혀 있으면 더 긴 쪽을 유지", 60_000L, guard.remainingMs())
    }

    @Test
    fun aSuccessOpensTheGateImmediately() {
        val guard = OnlineRequestGuard(clock = { 0L }, cooldownMs = 60_000L)
        guard.onBlocked()
        assertTrue(guard.isBlocked())
        guard.onSuccess()
        assertFalse(guard.isBlocked())
    }

    // ------------------------------------------------------------------ 응답 판별

    @Test
    fun automatedQueryPagesAreDetected() {
        assertTrue(looksLikeAutomatedQueryBlock("<html>... We're sorry... automated queries ...</html>"))
        assertTrue(looksLikeAutomatedQueryBlock("<title>Sorry...</title>"))
        assertTrue(looksLikeAutomatedQueryBlock("please solve this CAPTCHA"))
        assertTrue(looksLikeAutomatedQueryBlock("our systems have detected unusual traffic from your network"))
    }

    @Test
    fun normalTranslationsAreNotMistakenForBlocks() {
        assertFalse(looksLikeAutomatedQueryBlock("""[[["안녕","Hello",null,null,10]],null,"en"]"""))
        assertFalse(looksLikeAutomatedQueryBlock("""{"sentences":[{"trans":"안녕"}]}"""))
        assertFalse(looksLikeAutomatedQueryBlock(null))
        assertFalse(looksLikeAutomatedQueryBlock(""))
        assertFalse(looksLikeAutomatedQueryBlock("   "))
    }

    @Test
    fun onlyForbiddenAndTooManyRequestsCountAsRateLimits() {
        assertTrue(isRateLimitedStatus(429))
        assertTrue(isRateLimitedStatus(403))
        assertFalse(isRateLimitedStatus(200))
        assertFalse(isRateLimitedStatus(500))
        assertFalse(isRateLimitedStatus(404))
    }
}
