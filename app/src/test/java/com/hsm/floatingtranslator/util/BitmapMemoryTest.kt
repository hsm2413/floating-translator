package com.hsm.floatingtranslator.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 스크린샷 비트맵 할당 전 메모리 점검. 갤럭시 S22+ 와 샤오신패드 프로 13 해상도로 확인합니다.
 */
class BitmapMemoryTest {

    @Test
    fun galaxyS22PlusScreenshotIsAboutTenMegabytes() {
        // 2340 × 1080 × 4byte = 10,108,800 byte
        assertEquals(10_108_800L, BitmapMemory.bytesFor(2340, 1080))
    }

    @Test
    fun xiaoxinPadScreenshotIsAboutTwentyFiveMegabytes() {
        // 3200 × 2000 × 4byte = 25,600,000 byte
        assertEquals(25_600_000L, BitmapMemory.bytesFor(3200, 2000))
    }

    @Test
    fun invalidSizeNeedsNothing() {
        assertEquals(0L, BitmapMemory.bytesFor(0, 2000))
        assertEquals(0L, BitmapMemory.bytesFor(3200, -1))
        assertTrue(BitmapMemory.canAllocate(availableBytes = 0L, widthPx = 0, heightPx = 0))
    }

    @Test
    fun enoughHeapAllowsCapture() {
        val needed = BitmapMemory.bytesFor(3200, 2000)
        assertTrue(
            BitmapMemory.canAllocate(
                availableBytes = (needed * 2),
                widthPx = 3200,
                heightPx = 2000
            )
        )
    }

    @Test
    fun tightHeapSkipsCapture() {
        val needed = BitmapMemory.bytesFor(3200, 2000)
        assertFalse(
            BitmapMemory.canAllocate(
                availableBytes = needed + 1_000_000L, // 여유 1.5배에 못 미침
                widthPx = 3200,
                heightPx = 2000
            )
        )
    }

    @Test
    fun emptyHeapSkipsCapture() {
        assertFalse(BitmapMemory.canAllocate(availableBytes = 0L, widthPx = 2340, heightPx = 1080))
        assertFalse(BitmapMemory.canAllocate(availableBytes = -1L, widthPx = 2340, heightPx = 1080))
    }

    @Test
    fun availableHeapIsNeverNegative() {
        assertTrue(BitmapMemory.availableHeapBytes() >= 0L)
    }
}
