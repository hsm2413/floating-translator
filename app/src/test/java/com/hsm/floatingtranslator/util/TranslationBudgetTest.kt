package com.hsm.floatingtranslator.util

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "번역 버튼을 눌렀더니 로딩만 계속 돈다"의 원인(상한 없는 ML Kit 대기)을 다시 만들지 않도록
 * 단계별·전체 시간 예산이 지켜지는지 확인합니다.
 *
 * - 예산 계산은 결정적(주입한 경과 시간)으로,
 * - 실제 타임아웃·로딩 해제는 `runBlocking` + 짧은 예산으로 확인합니다.
 */
class TranslationBudgetTest {

    // ------------------------------------------------------------------ 예산 계산

    @Test
    fun defaultLimitsFollowTheAgreedNumbers() {
        val budget = TranslationBudget()
        assertEquals(30_000L, budget.overall)
        assertEquals("v3.1.0: 모델은 '확인'만 하므로 2초", 2_000L, budget.limitMs(TranslationBudget.Stage.MODEL))
        assertEquals(8_000L, budget.limitMs(TranslationBudget.Stage.OCR))
        assertEquals(5_000L, budget.limitMs(TranslationBudget.Stage.BLOCK))
        assertEquals(12_000L, budget.limitMs(TranslationBudget.Stage.BATCH))
    }

    @Test
    fun atStartEveryStageGetsItsOwnLimit() {
        val budget = TranslationBudget()
        assertEquals(2_000L, budget.stageTimeoutMs(TranslationBudget.Stage.MODEL, elapsedMs = 0L))
        assertEquals(8_000L, budget.stageTimeoutMs(TranslationBudget.Stage.OCR, elapsedMs = 0L))
        assertEquals(5_000L, budget.stageTimeoutMs(TranslationBudget.Stage.BLOCK, elapsedMs = 0L))
        assertEquals(12_000L, budget.stageTimeoutMs(TranslationBudget.Stage.BATCH, elapsedMs = 0L))
        assertFalse(budget.exhausted(0L))
    }

    /** v3.1.0: 모델이 없으면 2초만 확인하고 바로 온라인 블록 번역(12초)으로 넘어가야 합니다. */
    @Test
    fun onlineBatchingStillFitsInsideTheOverallBudget() {
        val budget = TranslationBudget()
        val afterModelCheck = budget.stageTimeoutMs(TranslationBudget.Stage.MODEL, elapsedMs = 0L)
        assertEquals(2_000L, afterModelCheck)
        assertEquals(12_000L, budget.stageTimeoutMs(TranslationBudget.Stage.BATCH, elapsedMs = afterModelCheck))
        assertTrue("모델 확인 + 블록 번역이 전체 예산 안에 들어갑니다", afterModelCheck + 12_000L < budget.overall)
        // 남은 예산이 줄면 블록 번역도 그만큼만 준다.
        assertEquals(3_000L, budget.stageTimeoutMs(TranslationBudget.Stage.BATCH, elapsedMs = 27_000L))
    }

    @Test
    fun laterStagesAreCappedByTheRemainingOverallBudget() {
        val budget = TranslationBudget()
        // OCR 상한(8초)보다 남은 예산(4초)이 적으면 4초만 준다.
        assertEquals(4_000L, budget.stageTimeoutMs(TranslationBudget.Stage.OCR, elapsedMs = 26_000L))
        // 블록 상한(5초)도 남은 예산에 잘린다.
        assertEquals(4_000L, budget.stageTimeoutMs(TranslationBudget.Stage.BLOCK, elapsedMs = 26_000L))
        assertEquals(400L, budget.stageTimeoutMs(TranslationBudget.Stage.BLOCK, elapsedMs = 29_600L))
    }

    @Test
    fun exhaustedBudgetGivesZeroToEveryStage() {
        val budget = TranslationBudget()
        for (elapsed in listOf(30_000L, 30_001L, 45_000L)) {
            assertTrue(budget.exhausted(elapsed))
            assertEquals(0L, budget.remainingMs(elapsed))
            TranslationBudget.Stage.values().forEach { stage ->
                assertEquals(0L, budget.stageTimeoutMs(stage, elapsed))
            }
        }
    }

    @Test
    fun clockGoingBackwardsNeverIncreasesTheBudget() {
        val budget = TranslationBudget()
        assertEquals(30_000L, budget.remainingMs(elapsedMs = -5_000L))
        assertEquals(8_000L, budget.stageTimeoutMs(TranslationBudget.Stage.OCR, elapsedMs = -5_000L))
    }

    @Test
    fun noStageCanEverOutlastTheOverallBudget() {
        val budget = TranslationBudget()
        var elapsed = 0L
        while (elapsed <= 60_000L) {
            val used = minOf(elapsed, budget.overall) // 예산이 끝난 뒤에는 더 기다리지 않는다
            TranslationBudget.Stage.values().forEach { stage ->
                val timeout = budget.stageTimeoutMs(stage, elapsed)
                assertTrue("$stage @$elapsed", timeout >= 0L)
                assertTrue("$stage @$elapsed 는 전체 예산을 넘지 않는다", used + timeout <= budget.overall)
            }
            elapsed += 250L
        }
    }

    @Test
    fun customBudgetIsUsedAsGiven() {
        val budget = TranslationBudget(
            overallMs = 1_000L,
            modelMs = 900L,
            ocrMs = 300L,
            blockMs = 200L,
            batchMs = 400L
        )
        assertEquals(900L, budget.stageTimeoutMs(TranslationBudget.Stage.MODEL, 0L))
        assertEquals(400L, budget.stageTimeoutMs(TranslationBudget.Stage.BATCH, 0L))
        // 남은 예산(100ms)이 블록 상한(200ms)보다 작으면 남은 만큼만 준다.
        assertEquals(100L, budget.stageTimeoutMs(TranslationBudget.Stage.BLOCK, 900L))
        assertEquals(0L, budget.stageTimeoutMs(TranslationBudget.Stage.BLOCK, 1_000L))
    }

    // ------------------------------------------------------------------ 실제 타임아웃

    @Test
    fun stageBudgetStopsACallThatNeverAnswers() = runBlocking {
        val budget = TranslationBudget(overallMs = 10_000L, blockMs = 120L)
        val startedAt = System.nanoTime()

        val result = budget.withStageBudget(TranslationBudget.Stage.BLOCK, elapsedMs = 0L) {
            delay(5_000L) // 응답이 오지 않는 ML Kit 호출
            "번역 결과"
        }
        val tookMs = (System.nanoTime() - startedAt) / 1_000_000

        assertNull("상한을 넘기면 null(실패)로 끝나야 합니다", result)
        assertTrue("상한(120ms) 근처에서 끝나야 합니다: ${tookMs}ms", tookMs < 2_000L)
    }

    @Test
    fun stageBudgetReturnsTheValueWhenTheCallAnswersInTime() = runBlocking {
        val budget = TranslationBudget(overallMs = 10_000L, blockMs = 5_000L)
        val result = budget.withStageBudget(TranslationBudget.Stage.BLOCK, elapsedMs = 0L) {
            delay(10L)
            "번역 결과"
        }
        assertNotNull(result)
        assertEquals("번역 결과", result)
    }

    @Test
    fun stageBudgetSkipsTheCallWhenTheOverallBudgetIsGone() = runBlocking {
        val budget = TranslationBudget(overallMs = 1_000L, blockMs = 200L)
        var ran = false
        val result = budget.withStageBudget(TranslationBudget.Stage.BLOCK, elapsedMs = 1_000L) {
            ran = true
            "번역 결과"
        }
        assertNull(result)
        assertFalse("예산이 없으면 호출 자체를 하지 않습니다", ran)
    }

    /**
     * `readAndTranslate` 의 구조(전체 상한 → finally 에서 진행 표시 해제)를 그대로 옮긴 확인.
     * 한 단계가 멈춰도 로딩 스피너는 전체 상한 안에서 반드시 꺼져야 합니다.
     */
    @Test
    fun loadingFlagIsReleasedEvenWhenAStageHangs() = runBlocking {
        val budget = TranslationBudget(overallMs = 200L, ocrMs = 80L, blockMs = 60L)
        var busy = false
        val startedAt = System.nanoTime()

        val finished = try {
            busy = true
            withStageBudgetOrNull(budget) {
                // 문자 인식이 응답하지 않는 상황: 단계 예산(80ms)이 먼저 끊는다.
                budget.withStageBudget(TranslationBudget.Stage.OCR, elapsedMs = 0L) { delay(5_000L) }
                // 예산을 거치지 않고 멈춰 버린 단계: 전체 상한(200ms)이 끊어야 한다.
                delay(5_000L)
                true
            }
        } finally {
            busy = false
        }
        val tookMs = (System.nanoTime() - startedAt) / 1_000_000

        assertNull("전체 상한을 넘기면 null 로 끝나야 합니다", finished)
        assertFalse("진행 표시는 반드시 꺼져야 합니다", busy)
        assertTrue("전체 상한(200ms) 근처에서 끝나야 합니다: ${tookMs}ms", tookMs < 2_000L)
    }

    /** 전체 상한만 두는 안전망(서비스의 `withTimeoutOrNull(readBudget.overall)`). */
    private suspend fun <T> withStageBudgetOrNull(
        budget: TranslationBudget,
        block: suspend () -> T
    ): T? = kotlinx.coroutines.withTimeoutOrNull(budget.overall) { block() }
}
