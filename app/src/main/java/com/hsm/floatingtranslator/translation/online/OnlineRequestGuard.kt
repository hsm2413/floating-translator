package com.hsm.floatingtranslator.translation.online

/**
 * 온라인 번역 요청이 일시적으로 거부(HTTP 429·403, "Sorry…"/캡차 페이지)됐을 때 **잠시 쉬는**
 * 규칙 (v3.1.0).
 *
 * 실시간 번역은 화면이 바뀔 때마다 묶음 요청(최대 5번)을 보냅니다. 서버가 "자동 요청"으로 보고
 * 거부하기 시작하면 계속 두드릴수록 더 오래 막히므로, 거부를 한 번 보면 [cooldownMs] 동안 요청을
 * 보내지 않고 바로 실패로 돌려줍니다. 기다린 뒤 성공하면 곧바로 해제됩니다.
 *
 * 시계를 주입받는 순수 로직이라 JVM 단위 테스트로 확인합니다.
 */
class OnlineRequestGuard(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS
) {

    @Volatile
    private var blockedUntilMs: Long = 0L

    /** 지금은 요청을 보내지 않는 상태인가. */
    fun isBlocked(now: Long = clock()): Boolean = now < blockedUntilMs

    /** 다시 시도할 때까지 남은 시간(ms). 막혀 있지 않으면 0. */
    fun remainingMs(now: Long = clock()): Long = (blockedUntilMs - now).coerceAtLeast(0L)

    /** 거부를 확인했습니다. 이미 막혀 있으면 더 긴 쪽을 유지합니다(연장만 됩니다). */
    fun onBlocked(now: Long = clock()) {
        val until = now + cooldownMs
        if (until > blockedUntilMs) blockedUntilMs = until
    }

    /** 요청이 정상 처리됐습니다. 곧바로 해제합니다. */
    fun onSuccess() {
        blockedUntilMs = 0L
    }

    companion object {
        /** 거부를 본 뒤 쉬는 시간. */
        const val DEFAULT_COOLDOWN_MS = 60_000L
    }
}

/** 서버가 "자동 요청"으로 거부했을 때 오는 응답인지(차단 안내 HTML·캡차). */
fun looksLikeAutomatedQueryBlock(body: String?): Boolean {
    val text = body?.lowercase().orEmpty()
    if (text.isEmpty()) return false
    // 정상 JSON 응답이면 절대 차단이 아닙니다.
    val trimmed = text.trimStart()
    if (trimmed.startsWith("[") || trimmed.startsWith("{")) return false
    return text.contains("sorry") ||
        text.contains("unusual traffic") ||
        text.contains("automated queries") ||
        text.contains("captcha") ||
        text.contains("recaptcha")
}

/** HTTP 상태 코드가 "잠시 쉬어야 하는" 응답인지. */
fun isRateLimitedStatus(code: Int): Boolean = code == 403 || code == 429
