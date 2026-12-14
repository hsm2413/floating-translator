package com.hsm.floatingtranslator.util

import kotlinx.coroutines.withTimeoutOrNull

/**
 * 한 번의 화면 읽기·번역에 쓸 수 있는 시간 예산 (v3.0.3).
 *
 * v3.0.2 까지는 ML Kit 호출(`await()`)에 아무 상한이 없었습니다. 특히
 * `MlKitTranslationEngine.translate()` 가 **블록마다** `downloadModelIfNeeded(...).await()` 를
 * 기다렸기 때문에, 번역 모델이 아직 없거나 Play Services·네트워크 상태로 다운로드가 멈추면
 * 첫 블록에서 영원히 멈췄습니다. 그동안 로딩 스피너는 계속 돌고 `workMutex` 는 잠긴 채로
 * 남아, 사용자가 다시 눌러도 같은 자리에서 기다리기만 했습니다.
 *
 * v3.1.0 부터 모델 준비는 번역의 전제가 아니게 되어(MODEL 단계는 '확인'만) MODEL 상한을
 * 2초로 줄였고, 화면 전체를 묶어 번역하는 BATCH 단계를 더했습니다.
 *
 * 그래서 단계마다 상한을 두고, 동시에 **한 번의 읽기 전체**에도 상한을 둡니다.
 * 각 단계에 주는 시간은 `min(단계 상한, 남은 전체 예산)` 입니다. 앞 단계가 예산을 많이 쓰면
 * 뒤 단계는 남은 만큼만 씁니다. 단계 상한의 합(2+8+5+12초)이 전체 상한(30초)보다 커도,
 * 어떤 조합에서도 전체 상한을 넘겨 기다리는 일은 없습니다.
 *
 * 시계는 호출자가 넘겨 줍니다(테스트에서 결정적으로 검증하려고).
 */
class TranslationBudget(
    private val overallMs: Long = OVERALL_MS,
    private val modelMs: Long = MODEL_MS,
    private val ocrMs: Long = OCR_MS,
    private val blockMs: Long = BLOCK_MS,
    private val batchMs: Long = BATCH_MS
) {

    /** 예산을 나눠 쓰는 단계. */
    enum class Stage { MODEL, OCR, BLOCK, BATCH }

    /** 한 번의 읽기 전체 상한(ms). */
    val overall: Long
        get() = overallMs

    /** 단계 자체의 상한(ms). */
    fun limitMs(stage: Stage): Long = when (stage) {
        Stage.MODEL -> modelMs
        Stage.OCR -> ocrMs
        Stage.BLOCK -> blockMs
        Stage.BATCH -> batchMs
    }

    /** 전체 예산 중 남은 시간(ms). 시계가 거꾸로 가도 전체 예산을 넘지 않습니다. */
    fun remainingMs(elapsedMs: Long): Long =
        (overallMs - elapsedMs.coerceAtLeast(0L)).coerceAtLeast(0L)

    /** 이번 단계에 줄 시간(ms) = min(단계 상한, 남은 전체 예산). 0 이면 이미 예산 소진. */
    fun stageTimeoutMs(stage: Stage, elapsedMs: Long): Long =
        minOf(limitMs(stage), remainingMs(elapsedMs))

    /** 전체 예산을 다 썼는지. */
    fun exhausted(elapsedMs: Long): Boolean = remainingMs(elapsedMs) <= 0L

    companion object {
        /** 한 번의 읽기·번역 전체 상한. 이 시간이 지나면 로딩 표시를 반드시 내립니다. */
        const val OVERALL_MS = 30_000L

        /**
         * 기기 안 모델이 있는지 확인하는 상한 (v3.1.0).
         * 모델 다운로드는 이제 번역의 전제가 아니므로 **기다리지 않습니다**. 확인이 2초 안에
         * 끝나지 않거나 모델이 없으면 곧바로 온라인 번역으로 갑니다.
         */
        const val MODEL_MS = 2_000L

        /** 문자 인식(접근성 노드 부족 시 스크린샷 OCR) 상한. */
        const val OCR_MS = 8_000L

        /** 블록 하나 번역 상한(개별 번역·폴백 경로). */
        const val BLOCK_MS = 5_000L

        /** 화면 전체 블록을 묶어 온라인으로 번역하는 상한. */
        const val BATCH_MS = 12_000L
    }
}

/**
 * 예산 안에서 단계 하나를 실행합니다.
 *
 * 남은 예산이 없으면 실행하지 않고 `null` 을, 상한을 넘기면 역시 `null` 을 돌려줍니다.
 * **타임아웃 없이 `await()` 하는 자리가 생기지 않도록** ML Kit 호출은 모두 이 함수를 거칩니다.
 */
suspend fun <T> TranslationBudget.withStageBudget(
    stage: TranslationBudget.Stage,
    elapsedMs: Long,
    block: suspend () -> T
): T? {
    val timeoutMs = stageTimeoutMs(stage, elapsedMs)
    if (timeoutMs <= 0L) return null
    return withTimeoutOrNull(timeoutMs) { block() }
}
