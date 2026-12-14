package com.hsm.floatingtranslator.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 실시간 읽기 간격. 게임처럼 내용 변경 이벤트가 끊이지 않는 화면에서 읽기가 과도하게
 * 반복되지 않도록 하는 규칙입니다.
 */
class ReadPacerTest {

    @Test
    fun defaultIntervalIsBase() {
        val pacer = ReadPacer()
        assertEquals(900L, pacer.currentIntervalMs)
    }

    @Test
    fun slowReadRaisesNextInterval() {
        val pacer = ReadPacer()
        pacer.onReadStart(0L)
        pacer.onReadFinished(durationMs = 2_000L, usedOcr = false)
        // 오래 걸린 읽기는 그 두 배(4초)까지 다음 간격을 늘립니다.
        assertEquals(4_000L, pacer.currentIntervalMs)
        assertEquals(4_000L, pacer.remainingIntervalMs(0L))
        assertEquals(1_000L, pacer.remainingIntervalMs(3_000L))
        assertEquals(0L, pacer.remainingIntervalMs(4_000L))
    }

    @Test
    fun intervalIsCapped() {
        val pacer = ReadPacer()
        pacer.onReadStart(0L)
        pacer.onReadFinished(durationMs = 30_000L, usedOcr = true)
        assertEquals(6_000L, pacer.currentIntervalMs)
    }

    @Test
    fun ocrReadHasLongerFloor() {
        val pacer = ReadPacer()
        pacer.onReadStart(0L)
        // 빠르게 끝난 OCR 읽기도 최소 2.4초는 쉬어야 합니다(스크린샷은 화면을 가립니다).
        pacer.onReadFinished(durationMs = 120L, usedOcr = true)
        assertEquals(2_400L, pacer.currentIntervalMs)
    }

    @Test
    fun fastNodeReadKeepsBaseInterval() {
        val pacer = ReadPacer()
        pacer.onReadStart(0L)
        pacer.onReadFinished(durationMs = 150L, usedOcr = false)
        assertEquals(900L, pacer.currentIntervalMs)
    }

    @Test
    fun sameScreenBacksOff() {
        val pacer = ReadPacer()
        pacer.onReadFinished(durationMs = 100L, usedOcr = false)
        repeat(5) { pacer.onSameScreen() }
        assertTrue(pacer.currentIntervalMs > 900L)
        assertEquals(6_000L, pacer.currentIntervalMs)
    }

    @Test
    fun newScreenResetsToScreenFloor() {
        val pacer = ReadPacer()
        pacer.onReadFinished(durationMs = 100L, usedOcr = true)
        pacer.onSameScreen()
        pacer.onSameScreen()
        assertTrue(pacer.currentIntervalMs > 2_400L)

        pacer.onNewScreen()
        assertEquals(2_400L, pacer.currentIntervalMs)
    }

    @Test
    fun eventTimeIsTracked() {
        val pacer = ReadPacer()
        pacer.onEvent(1_234L)
        assertEquals(1_234L, pacer.lastEventAtMs)
    }
}
