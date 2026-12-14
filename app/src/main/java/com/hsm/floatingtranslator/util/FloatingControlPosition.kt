package com.hsm.floatingtranslator.util

/**
 * 플로팅 컨트롤(번역 바) 창의 **위치 계산**만 모아 둔 순수 로직. 안드로이드 API를 쓰지 않으므로
 * JVM 단위 테스트에서 그대로 시험합니다.
 *
 * v3.0.1 은 이 계산을 서비스 안에서 하면서, 끌기·스냅·경계 보정에 컨트롤 바 전체가 아니라
 * 48dp 짜리 `文A` 자식 버튼의 크기를 넘겼습니다. 그래서
 * - 화면 오른쪽/아래로 끌면 바가 화면 밖으로 밀려 일부가 사라지고,
 * - `WindowManager.updateViewLayout` 도 자식 뷰로 호출해 창이 제대로 따라오지 않았습니다.
 *
 * 여기서는 "옮길 대상은 컨트롤 바 하나"라는 규칙을 함수 시그니처로 고정합니다. 모든 함수는
 * 화면 좌표(px, 상태바 아래·내비게이션바 위 안전 영역 기준)를 받고 같은 좌표계로 돌려줍니다.
 */
object FloatingControlPosition {

    /** 상태바·내비게이션바·컷아웃을 뺀 안전 영역(화면 좌표, px). */
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val centerX: Int get() = left + width / 2

        /** 계산에 쓸 수 있는 영역인지(회전 직후 0 크기 등은 쓰지 않습니다). */
        fun isUsable(): Boolean = width > 0 && height > 0
    }

    /** 창의 왼쪽 위 모서리(WindowManager.LayoutParams 의 x·y). */
    data class Position(val x: Int, val y: Int)

    /**
     * x 를 컨트롤이 안전 영역 안에 완전히 들어오도록 보정합니다.
     *
     * @param widthPx 컨트롤 바 **전체**의 폭(자식 버튼이 아님).
     */
    fun clampX(x: Int, bounds: Bounds, widthPx: Int, marginPx: Int): Int {
        val min = bounds.left + marginPx
        val max = (bounds.right - widthPx - marginPx).coerceAtLeast(min)
        return x.coerceIn(min, max)
    }

    /** y 를 컨트롤이 안전 영역 안에 완전히 들어오도록 보정합니다. */
    fun clampY(y: Int, bounds: Bounds, heightPx: Int, marginPx: Int): Int {
        val min = bounds.top + marginPx
        val max = (bounds.bottom - heightPx - marginPx).coerceAtLeast(min)
        return y.coerceIn(min, max)
    }

    /** [clampX]·[clampY] 를 한 번에. */
    fun clamp(
        position: Position,
        bounds: Bounds,
        widthPx: Int,
        heightPx: Int,
        marginPx: Int
    ): Position = Position(
        clampX(position.x, bounds, widthPx, marginPx),
        clampY(position.y, bounds, heightPx, marginPx)
    )

    /**
     * 끌기를 놓았을 때 붙을 x. 화면 가운데를 기준으로 가까운 쪽 가장자리를 고릅니다.
     * 컨트롤이 안전 영역보다 넓으면 왼쪽 목표 하나로 모읍니다.
     */
    fun snapX(x: Int, bounds: Bounds, widthPx: Int, marginPx: Int): Int {
        val leftTarget = bounds.left + marginPx
        val rightTarget = (bounds.right - widthPx - marginPx).coerceAtLeast(leftTarget)
        return if (x + widthPx / 2 < bounds.centerX) leftTarget else rightTarget
    }

    /**
     * 끌기 시작 위치에서 손가락 이동량만큼 옮긴 위치(아직 화면 밖이어도 됨).
     * 놓을 때 [clamp]·[snapX] 로 다듬습니다.
     */
    fun dragTo(
        start: Position,
        dxPx: Float,
        dyPx: Float,
        bounds: Bounds,
        widthPx: Int,
        heightPx: Int,
        marginPx: Int
    ): Position = clamp(
        Position(start.x + dxPx.toInt(), start.y + dyPx.toInt()),
        bounds,
        widthPx,
        heightPx,
        marginPx
    )
}
