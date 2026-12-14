package com.hsm.floatingtranslator.util

/**
 * 실시간 읽기의 **간격**을 정하는 순수 로직. 안드로이드 API를 쓰지 않으므로 JVM에서 시험합니다.
 *
 * 게임처럼 `TYPE_WINDOW_CONTENT_CHANGED` 가 끊임없이 오는 앱에서 v3.0.0 은 이벤트마다
 * 디바운스 작업을 취소·재생성했고, 간격 제한은 "내용이 바뀐 읽기"에서만 갱신되어
 * 사실상 매번 화면 전체를 다시 읽었습니다. 그 결과 접근성 트리 순회·스크린샷·번역이
 * 쉬지 않고 돌았습니다.
 *
 * 여기서는 세 가지로 부하를 묶습니다.
 * - **기본 간격**: 읽기 시작 시각 기준 최소 간격([remainingIntervalMs]).
 * - **무거운 읽기 보정**: 스크린샷 OCR 을 쓴 읽기, 오래 걸린 읽기는 간격을 늘립니다.
 * - **같은 화면 물러서기**: 같은 화면이 반복되면 간격을 곱으로 늘려 상한까지 물러섭니다.
 */
class ReadPacer(
    /** 노드만 읽는 보통 읽기의 최소 간격. */
    private val baseIntervalMs: Long = 900L,
    /** 스크린샷 OCR 을 쓴 읽기의 최소 간격(화면을 잠깐 가리고, 메모리를 크게 씁니다). */
    private val ocrIntervalMs: Long = 2_400L,
    /** 어떤 경우에도 이보다 자주 읽지 않습니다. */
    private val maxIntervalMs: Long = 6_000L,
    /** 같은 화면이 반복될 때 간격을 늘리는 배수. */
    private val sameScreenGrowth: Float = 1.6f
) {

    /** 마지막 접근성 이벤트 시각(디바운스 판단에 씁니다). */
    var lastEventAtMs: Long = 0L
        private set

    private var lastReadStartMs = 0L
    private var baseForCurrentScreenMs = baseIntervalMs
    private var intervalMs = baseIntervalMs

    /** 지금 적용 중인 최소 간격. */
    val currentIntervalMs: Long get() = intervalMs

    fun onEvent(nowMs: Long) {
        lastEventAtMs = nowMs
    }

    /** 읽기를 시작한 시각. 다음 읽기는 이 시각 + 간격 이후에 시작합니다. */
    fun onReadStart(nowMs: Long) {
        lastReadStartMs = nowMs
    }

    /**
     * 읽기 하나가 끝났을 때. 오래 걸린 읽기·OCR 을 쓴 읽기는 다음 간격을 늘립니다.
     * 같은 화면 물러서기 배수는 초기화됩니다(새 판단의 시작).
     */
    fun onReadFinished(durationMs: Long, usedOcr: Boolean) {
        val floor = if (usedOcr) ocrIntervalMs else baseIntervalMs
        baseForCurrentScreenMs = floor
        val byDuration = (durationMs * 2).coerceAtLeast(floor)
        intervalMs = byDuration.coerceIn(baseIntervalMs, maxIntervalMs)
    }

    /** 같은 화면이 또 나왔을 때: 간격을 늘려 상한까지 물러섭니다. */
    fun onSameScreen() {
        intervalMs = (intervalMs * sameScreenGrowth).toLong()
            .coerceIn(baseIntervalMs, maxIntervalMs)
    }

    /** 화면이 실제로 바뀌었을 때: 이 화면 종류의 기본 간격으로 되돌립니다. */
    fun onNewScreen() {
        intervalMs = baseForCurrentScreenMs
    }

    /** 다음 읽기까지 남은 시간(0 이면 바로 가능). */
    fun remainingIntervalMs(nowMs: Long): Long =
        (lastReadStartMs + intervalMs - nowMs).coerceAtLeast(0L)
}
