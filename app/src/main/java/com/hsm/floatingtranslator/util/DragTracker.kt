package com.hsm.floatingtranslator.util

import kotlin.math.abs

/**
 * 손가락 움직임을 **탭**과 **끌기**로 가르는 순수 로직(안드로이드 API 없음 → JVM 시험 가능).
 *
 * 플로팅 컨트롤은 한 버튼으로 두 가지 일을 합니다: 짧게 누르면 지금 화면을 번역하고,
 * 끌면 컨트롤 바가 따라 움직입니다. 그 판단을 화면 코드에서 떼어 내 규칙을 고정합니다.
 *
 * - 손가락이 [touchSlopPx] 를 **넘게** 움직여야 끌기로 봅니다(그 전에는 탭 후보).
 * - 끌기가 시작되면 그 제스처는 끝까지 끌기이고, 놓아도 탭으로 처리하지 않습니다.
 * - 움직이지 않고 [longPressTimeoutMs] 이상 눌렀다 떼면 탭도 끌기도 아닙니다.
 */
class DragTracker(private val touchSlopPx: Float) {

    enum class Gesture { NONE, TAP, DRAG }

    private var downX = 0f
    private var downY = 0f
    private var downAtMs = 0L
    private var dragging = false

    /** 지금 손가락이 움직인 총 거리(px). */
    var dxPx: Float = 0f
        private set
    var dyPx: Float = 0f
        private set

    val isDragging: Boolean get() = dragging

    fun onDown(rawX: Float, rawY: Float, atMs: Long) {
        downX = rawX
        downY = rawY
        downAtMs = atMs
        dragging = false
        dxPx = 0f
        dyPx = 0f
    }

    /**
     * 손가락이 움직였을 때. 끌기가 시작됐거나 이미 끌고 있으면 true 입니다.
     * 처음 true 가 된 순간이 "끌기 시작"입니다.
     */
    fun onMove(rawX: Float, rawY: Float): Boolean {
        dxPx = rawX - downX
        dyPx = rawY - downY
        if (!dragging && (abs(dxPx) > touchSlopPx || abs(dyPx) > touchSlopPx)) {
            dragging = true
        }
        return dragging
    }

    /** 손가락을 뗐을 때 이 제스처가 무엇이었는지. */
    fun onUp(rawX: Float, rawY: Float, atMs: Long, longPressTimeoutMs: Long): Gesture {
        dxPx = rawX - downX
        dyPx = rawY - downY
        val moved = abs(dxPx) > touchSlopPx || abs(dyPx) > touchSlopPx
        val gesture = when {
            dragging || moved -> Gesture.DRAG
            atMs - downAtMs < longPressTimeoutMs -> Gesture.TAP
            else -> Gesture.NONE
        }
        dragging = false
        return gesture
    }

    /** 취소 등으로 제스처를 버립니다. */
    fun reset() {
        dragging = false
        dxPx = 0f
        dyPx = 0f
    }
}
