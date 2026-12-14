package com.hsm.floatingtranslator.util

import com.hsm.floatingtranslator.util.DragTracker.Gesture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 탭(번역)과 끌기(이동)를 가르는 규칙. */
class DragTrackerTest {

    private val slop = 20f
    private val longPress = 500L

    private fun tracker() = DragTracker(slop)

    @Test
    fun `a short press without movement is a tap`() {
        val t = tracker()
        t.onDown(100f, 200f, 0L)
        assertEquals(Gesture.TAP, t.onUp(102f, 199f, 120L, longPress))
    }

    @Test
    fun `a long press without movement is neither tap nor drag`() {
        val t = tracker()
        t.onDown(100f, 200f, 0L)
        assertEquals(Gesture.NONE, t.onUp(100f, 200f, 900L, longPress))
    }

    @Test
    fun `movement beyond the slop becomes a drag`() {
        val t = tracker()
        t.onDown(100f, 200f, 0L)
        assertFalse(t.onMove(105f, 205f))
        assertFalse(t.isDragging)
        assertTrue(t.onMove(100f, 260f))
        assertTrue(t.isDragging)
        assertEquals(Gesture.DRAG, t.onUp(100f, 260f, 150L, longPress))
    }

    @Test
    fun `exactly the slop is not yet a drag`() {
        val t = tracker()
        t.onDown(0f, 0f, 0L)
        assertFalse(t.onMove(slop, 0f))
        assertFalse(t.isDragging)
        assertEquals(Gesture.TAP, t.onUp(slop, 0f, 100L, longPress))
    }

    @Test
    fun `a drag never turns into a tap even if it comes back`() {
        val t = tracker()
        t.onDown(100f, 100f, 0L)
        t.onMove(400f, 100f)
        assertTrue(t.isDragging)
        // 손가락이 제자리로 돌아와도 이 제스처는 끌기다.
        assertEquals(Gesture.DRAG, t.onUp(100f, 100f, 200L, longPress))
    }

    @Test
    fun `offset is reported in pixels from the down point`() {
        val t = tracker()
        t.onDown(300f, 400f, 0L)
        t.onMove(360f, 340f)
        assertEquals(60f, t.dxPx, 0.001f)
        assertEquals(-60f, t.dyPx, 0.001f)
        t.onMove(250f, 500f)
        assertEquals(-50f, t.dxPx, 0.001f)
        assertEquals(100f, t.dyPx, 0.001f)
    }

    @Test
    fun `a new touch starts clean`() {
        val t = tracker()
        t.onDown(0f, 0f, 0L)
        t.onMove(500f, 0f)
        assertTrue(t.isDragging)
        t.onDown(10f, 10f, 1_000L)
        assertFalse(t.isDragging)
        assertEquals(0f, t.dxPx, 0.001f)
        assertEquals(Gesture.TAP, t.onUp(10f, 10f, 1_100L, longPress))
    }

    @Test
    fun `reset drops the current drag`() {
        val t = tracker()
        t.onDown(0f, 0f, 0L)
        t.onMove(500f, 0f)
        t.reset()
        assertFalse(t.isDragging)
        assertEquals(0f, t.dyPx, 0.001f)
    }
}
