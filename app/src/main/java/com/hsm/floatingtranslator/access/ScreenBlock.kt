package com.hsm.floatingtranslator.access

import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min

/**
 * 화면에서 읽어 낸 글자 한 덩어리와, 그 글자가 실제로 그려져 있는 화면 좌표.
 *
 * 좌표는 접근성 `getBoundsInScreen()` / 스크린샷 OCR `boundingBox` 그대로의 **물리 화면
 * 픽셀**입니다. 그래서 같은 좌표계로 맞춘 전체 화면 오버레이 위에 그대로 그리면 원문 글자
 * 위에 번역문이 겹칩니다.
 */
data class ScreenBlock(
    val text: String,
    val rect: Rect,
    val source: Source = Source.NODE
) {
    enum class Source { NODE, OCR }
}

/**
 * 서로 다른 출처(접근성 노드 / OCR)에서 모은 블록을 화면에 그리기 좋은 단위로 다듬습니다.
 *
 * - [toLines] 같은 줄에 있는 조각들을 하나로 합칩니다(단어·구간별 노드 → 한 줄).
 * - [mergeWithOcr] OCR 이 접근성 노드와 겹치는 줄을 다시 그리지 않도록 중복을 걸러 냅니다.
 * - [dedupe] 부모/자식 노드나 OCR 중복처럼 같은 자리를 두 번 덮는 블록을 하나만 남깁니다.
 *
 * 안드로이드 프레임워크 없이 [Rect] 만 쓰므로 그대로 시험할 수 있습니다.
 */
object ScreenBlockMerger {

    /** 화면 하나에 그릴 번역 블록 상한. 그 이상은 읽어도 번역이 너무 느려집니다. */
    const val MAX_BLOCKS = 90

    /** 두 블록이 이만큼(작은 쪽 면적 대비) 겹치면 같은 글자를 두 번 그린 것으로 봅니다. */
    private const val DUPLICATE_OVERLAP = 0.6f

    /** OCR 줄이 노드 블록과 이만큼 겹치면 노드 쪽 글자를 믿고 OCR 줄을 버립니다. */
    private const val OCR_COVERED_OVERLAP = 0.35f

    /** 같은 줄로 보려면 세로로 이만큼은 겹쳐야 합니다(작은 쪽 높이 대비). */
    private const val LINE_VERTICAL_OVERLAP = 0.55f

    /** 같은 줄 조각 사이로 허용하는 가로 간격(글자 높이 배수). */
    private const val LINE_MAX_GAP_FACTOR = 2.2f

    /** 합친 줄이 화면 폭의 이 비율을 넘으면 다른 열로 보고 합치지 않습니다. */
    private const val LINE_MAX_WIDTH_RATIO = 0.94f

    /** 화면 위에서 읽는 순서(위 → 아래, 왼쪽 → 오른쪽). */
    val readingOrder: Comparator<ScreenBlock> =
        compareBy({ it.rect.top }, { it.rect.left }, { it.rect.bottom })

    /** 같은 줄의 조각들을 한 줄 블록으로 합칩니다. */
    fun toLines(blocks: List<ScreenBlock>, screenWidth: Int): List<ScreenBlock> {
        if (blocks.size <= 1) return blocks
        val sorted = blocks.sortedWith(readingOrder)
        val merged = ArrayList<MutableBlock>(sorted.size)
        for (block in sorted) {
            var target: MutableBlock? = null
            var checked = 0
            for (index in merged.indices.reversed()) {
                val candidate = merged[index]
                if (candidate.canAppend(block, screenWidth)) {
                    target = candidate
                    break
                }
                checked++
                if (checked >= 8) break
            }
            if (target != null) target.append(block) else merged.add(MutableBlock(block))
        }
        return merged.map { it.toBlock() }.sortedWith(readingOrder)
    }

    /** 접근성 노드 블록과 OCR 블록을 합치고, 같은 자리를 두 번 덮는 블록을 정리합니다. */
    fun mergeWithOcr(nodeBlocks: List<ScreenBlock>, ocrBlocks: List<ScreenBlock>): List<ScreenBlock> {
        if (ocrBlocks.isEmpty()) return dedupe(nodeBlocks)
        val extra = ArrayList<ScreenBlock>()
        for (ocr in ocrBlocks) {
            val covered = nodeBlocks.any { node ->
                val overlap = overlapRatio(ocr.rect, node.rect)
                overlap >= OCR_COVERED_OVERLAP ||
                    (node.text.contains(ocr.text, ignoreCase = true) && overlap >= 0.2f)
            }
            if (!covered) extra.add(ocr)
        }
        return dedupe(nodeBlocks + extra)
    }

    /**
     * 같은 자리를 덮는 블록 중 하나만 남깁니다(글자가 많은 쪽 → 넓은 쪽 우선).
     * 부모 노드와 자식 노드가 같은 글자를 갖는 경우, OCR 이 같은 줄을 두 번 읽은 경우를 정리합니다.
     */
    fun dedupe(blocks: List<ScreenBlock>): List<ScreenBlock> {
        if (blocks.size <= 1) return blocks
        val scored = blocks.sortedWith(
            compareByDescending<ScreenBlock> { it.letterCount() }
                .thenByDescending { it.rect.width().toLong() * it.rect.height() }
        )
        val kept = ArrayList<ScreenBlock>(scored.size)
        for (block in scored) {
            val duplicate = kept.any { other -> overlapRatio(block.rect, other.rect) >= DUPLICATE_OVERLAP }
            if (!duplicate) kept.add(block)
        }
        return kept.sortedWith(readingOrder)
    }

    /** 두 사각형이 겹치는 넓이를 작은 쪽 넓이로 나눈 값(0..1). */
    fun overlapRatio(a: Rect, b: Rect): Float {
        val width = min(a.right, b.right) - max(a.left, b.left)
        val height = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (width <= 0 || height <= 0) return 0f
        val intersection = width.toLong() * height
        val smaller = min(
            a.width().toLong() * a.height(),
            b.width().toLong() * b.height()
        )
        if (smaller <= 0L) return 0f
        return (intersection.toFloat() / smaller).coerceIn(0f, 1f)
    }

    private fun ScreenBlock.letterCount(): Int = text.count { it.isLetterOrDigit() }

    private class MutableBlock(first: ScreenBlock) {
        val rect = Rect(first.rect)
        private val texts = ArrayList<String>().apply { add(first.text) }

        fun canAppend(block: ScreenBlock, screenWidth: Int): Boolean {
            val a: Rect = rect
            val b: Rect = block.rect
            val minHeight = min(a.height(), b.height()).coerceAtLeast(1)
            val overlapY = min(a.bottom, b.bottom) - max(a.top, b.top)
            if (overlapY < minHeight * LINE_VERTICAL_OVERLAP) return false
            val gap = b.left - a.right
            if (gap < -minHeight) return false
            if (gap > minHeight * LINE_MAX_GAP_FACTOR) return false
            val unionWidth = max(a.right, b.right) - min(a.left, b.left)
            if (screenWidth > 0 && unionWidth > screenWidth * LINE_MAX_WIDTH_RATIO) return false
            return true
        }

        fun append(block: ScreenBlock) {
            rect.union(block.rect)
            texts.add(block.text)
        }

        fun toBlock(): ScreenBlock = ScreenBlock(texts.joinToString(" "), Rect(rect))
    }
}
