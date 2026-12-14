package com.hsm.floatingtranslator.util

/**
 * 스크린샷 비트맵을 만들기 전에 힙 여유를 확인하는 순수 계산.
 *
 * `AccessibilityService.takeScreenshot` 은 화면 전체 크기의 ARGB_8888 비트맵을 만듭니다.
 * 3200×2000 태블릿이면 25.6MB, 2340×1080 이면 약 10MB 입니다. 게임과 함께 쓰면 전체
 * 메모리가 이미 빠듯한 상태라, 이 할당이 `OutOfMemoryError` 로 터지면 서비스 프로세스가
 * 그대로 죽습니다(v3.0.0 의 튕김 경로). 할당 전에 여유를 보고, 부족하면 OCR 만 건너뜁니다
 * (노드 글자·번역은 그대로 동작).
 */
object BitmapMemory {

    /** ARGB_8888 = 픽셀당 4바이트. */
    private const val BYTES_PER_PIXEL = 4

    /** 이 정도의 여유를 남겨 두고 할당합니다(임시 복사·GC 여유). */
    const val SAFETY_FACTOR = 1.5f

    /** 화면 크기의 ARGB_8888 비트맵이 차지하는 바이트. */
    fun bytesFor(widthPx: Int, heightPx: Int): Long {
        if (widthPx <= 0 || heightPx <= 0) return 0L
        return widthPx.toLong() * heightPx.toLong() * BYTES_PER_PIXEL
    }

    /** 지금 힙에서 더 쓸 수 있는 바이트(최대 힙 − 사용 중). */
    fun availableHeapBytes(runtime: Runtime = Runtime.getRuntime()): Long {
        val used = runtime.totalMemory() - runtime.freeMemory()
        return (runtime.maxMemory() - used).coerceAtLeast(0L)
    }

    /** [availableBytes] 여유로 [widthPx]×[heightPx] 비트맵을 안전하게 만들 수 있는지. */
    fun canAllocate(
        availableBytes: Long,
        widthPx: Int,
        heightPx: Int,
        safetyFactor: Float = SAFETY_FACTOR
    ): Boolean {
        val needed = bytesFor(widthPx, heightPx)
        if (needed <= 0L) return true
        if (availableBytes <= 0L) return false
        return availableBytes >= (needed * safetyFactor).toLong()
    }
}
