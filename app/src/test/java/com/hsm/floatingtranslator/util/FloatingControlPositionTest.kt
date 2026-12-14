package com.hsm.floatingtranslator.util

import com.hsm.floatingtranslator.util.FloatingControlPosition.Bounds
import com.hsm.floatingtranslator.util.FloatingControlPosition.Position
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 플로팅 컨트롤 위치 계산: 화면 안에 완전히 남는지, 가장자리 스냅이 맞는지. */
class FloatingControlPositionTest {

    /** 갤럭시 S22+ 세로: 1080×2340, 상태바 70, 내비게이션바 60. */
    private val phone = Bounds(left = 0, top = 70, right = 1080, bottom = 2280)

    /** 컨트롤 바 전체 크기(214dp ≈ 600px, 56dp ≈ 157px). */
    private val barWidth = 600
    private val barHeight = 157
    private val margin = 17

    @Test
    fun `bounds reports size and centre`() {
        assertEquals(1080, phone.width)
        assertEquals(2210, phone.height)
        assertEquals(540, phone.centerX)
        assertTrue(phone.isUsable())
    }

    @Test
    fun `empty bounds are not usable`() {
        assertTrue(!Bounds(0, 0, 0, 0).isUsable())
        assertTrue(!Bounds(500, 500, 400, 900).isUsable())
    }

    @Test
    fun `clamp keeps a position that is already inside`() {
        assertEquals(300, FloatingControlPosition.clampX(300, phone, barWidth, margin))
        assertEquals(900, FloatingControlPosition.clampY(900, phone, barHeight, margin))
    }

    @Test
    fun `clamp pulls the bar back from the right and bottom edges`() {
        // 바 전체 폭(600)을 기준으로 계산해야 한다. 자식 버튼(48dp≈134px)으로 계산하면
        // 1080-134-17 = 929 가 되어 바의 오른쪽 466px 이 화면 밖으로 나간다.
        assertEquals(
            1080 - barWidth - margin,
            FloatingControlPosition.clampX(2000, phone, barWidth, margin)
        )
        assertEquals(
            2280 - barHeight - margin,
            FloatingControlPosition.clampY(5000, phone, barHeight, margin)
        )
    }

    @Test
    fun `clamp pulls the bar back from the left and top edges`() {
        assertEquals(margin, FloatingControlPosition.clampX(-500, phone, barWidth, margin))
        assertEquals(70 + margin, FloatingControlPosition.clampY(-500, phone, barHeight, margin))
    }

    @Test
    fun `clamp collapses to one edge when the bar is wider than the area`() {
        val narrow = Bounds(0, 0, 400, 800)
        assertEquals(margin, FloatingControlPosition.clampX(100, narrow, barWidth, margin))
        val short = Bounds(0, 0, 1080, 100)
        assertEquals(margin, FloatingControlPosition.clampY(90, short, barHeight, margin))
    }

    @Test
    fun `clamp treats a not-yet-laid-out view as zero sized`() {
        // 배치 전(width=0)에도 값이 망가지지 않아야 한다.
        assertEquals(1080 - margin, FloatingControlPosition.clampX(2000, phone, 0, margin))
    }

    @Test
    fun `snap goes to the nearest edge`() {
        assertEquals(margin, FloatingControlPosition.snapX(100, phone, barWidth, margin))
        assertEquals(
            1080 - barWidth - margin,
            FloatingControlPosition.snapX(900, phone, barWidth, margin)
        )
    }

    @Test
    fun `snap uses the bar centre not its left edge`() {
        // x=300 이면 바 가운데는 600 → 화면 중심(540)보다 오른쪽이므로 오른쪽으로 붙는다.
        assertEquals(
            1080 - barWidth - margin,
            FloatingControlPosition.snapX(300, phone, barWidth, margin)
        )
        // x=200 이면 가운데 500 → 화면 중심보다 왼쪽이므로 왼쪽.
        assertEquals(margin, FloatingControlPosition.snapX(200, phone, barWidth, margin))
    }

    @Test
    fun `snap collapses to the left edge when the bar is wider than the area`() {
        val narrow = Bounds(0, 0, 400, 800)
        assertEquals(margin, FloatingControlPosition.snapX(350, narrow, barWidth, margin))
    }

    @Test
    fun `dragTo follows the finger and stays inside the screen`() {
        val start = Position(200, 800)
        val moved = FloatingControlPosition.dragTo(
            start, dxPx = 50f, dyPx = -100f,
            bounds = phone, widthPx = barWidth, heightPx = barHeight, marginPx = margin
        )
        assertEquals(250, moved.x)
        assertEquals(700, moved.y)
    }

    @Test
    fun `dragTo stops at the right edge instead of leaving a gap`() {
        val start = Position(400, 800)
        val moved = FloatingControlPosition.dragTo(
            start, dxPx = 120f, dyPx = 0f,
            bounds = phone, widthPx = barWidth, heightPx = barHeight, marginPx = margin
        )
        assertEquals(1080 - barWidth - margin, moved.x)
    }

    @Test
    fun `dragTo cannot push the bar off screen`() {
        val start = Position(400, 800)
        val beyond = FloatingControlPosition.dragTo(
            start, dxPx = 5000f, dyPx = 5000f,
            bounds = phone, widthPx = barWidth, heightPx = barHeight, marginPx = margin
        )
        assertEquals(1080 - barWidth - margin, beyond.x)
        assertEquals(2280 - barHeight - margin, beyond.y)
    }

    @Test
    fun `dragTo with an unknown bar size still keeps the top-left corner inside`() {
        val zero = FloatingControlPosition.dragTo(
            Position(0, 0), dxPx = -1000f, dyPx = -1000f,
            bounds = phone, widthPx = 0, heightPx = 0, marginPx = margin
        )
        assertEquals(margin, zero.x)
        assertEquals(70 + margin, zero.y)
    }

    @Test
    fun `tablet bounds are handled the same way`() {
        // 샤오신패드 프로 13 세로(3200×2000 기준, 상태바 60).
        val tablet = Bounds(0, 60, 2000, 3200)
        assertEquals(2000 - 900 - 20, FloatingControlPosition.clampX(9999, tablet, 900, 20))
        assertEquals(20, FloatingControlPosition.snapX(80, tablet, 900, 20))
    }
}
