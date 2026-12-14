package com.hsm.floatingtranslator.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.Log
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * 화면 전체를 덮는 투명 뷰 하나에, 번역문을 **원문 글자가 있던 자리 그대로** 그립니다.
 *
 * - 배경은 어두운 반투명 둥근 박스(`#D9181A20`), 글자는 흰색이라 어떤 화면 위에서도 읽힙니다.
 * - 박스 크기는 원문 블록의 [Rect] 를 그대로 쓰고, 번역문 길이에 맞춰 글자 크기를 줄여
 *   박스 안에 맞춥니다(최소 크기보다 작아지면 말줄임).
 * - 좌표는 `getBoundsInScreen()` / OCR `boundingBox` 와 같은 화면 픽셀 좌표입니다. 윈도우가
 *   화면 (0,0) 에 붙어 있지 않은 경우까지 대비해 [getLocationOnScreen] 만큼 되돌려 그립니다.
 *
 * 뷰 자체는 터치를 받지 않습니다(`FLAG_NOT_TOUCHABLE`). 번역문이 떠 있어도 뒤의 앱을 그대로
 * 스크롤하고 누를 수 있습니다.
 */
class TranslationOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private companion object {
        const val TAG = "TranslationOverlay"
    }

    /** 번역할 블록 하나. [translated] 가 채워지면 화면에 그려집니다. */
    class Item(val original: String, val bounds: Rect) {
        var translated: String? = null
        internal var layout: TextLayout? = null
        internal var layoutWidth = 0
        internal var layoutHeight = 0
    }

    /** 박스 안에 맞춘 줄 묶음. */
    class TextLayout(
        val lines: List<String>,
        val textSizePx: Float,
        val lineHeightPx: Float
    )

    private val items = ArrayList<Item>()

    /**
     * 번역 작업 세대. 새 화면을 읽을 때마다 올려, 늦게 도착한 예전 번역을 무시합니다.
     * 번역 루프가 작업 스레드에서 [isCurrent] 로 읽으므로 volatile 입니다.
     */
    @Volatile
    private var generation = 0

    private val density = resources.displayMetrics.density
    private val boxRadius = 5f * density
    private val padHorizontal = 2.5f * density
    private val padVertical = 1.5f * density
    private val minTextSize = 7.5f * density
    private val maxTextSize = 18f * density

    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        // 어두운 반투명: 밝은 화면·사진 위에서도 흰 글자가 읽힙니다.
        color = 0xD9181A20.toInt()
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    private val boxRect = RectF()
    private val location = IntArray(2)

    init {
        isFocusable = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** 새 화면의 블록으로 갈아 끼우고 이번 세대 번호를 돌려줍니다. */
    fun setItems(newItems: List<Item>): Int {
        generation++
        items.clear()
        items.addAll(newItems)
        postInvalidateOnAnimation()
        return generation
    }

    fun isCurrent(candidate: Int): Boolean = candidate == generation

    /**
     * 번역 하나를 채우고 그 자리만 다시 그립니다.
     * @return 이 세대가 아직 화면에 떠 있으면 true
     */
    fun updateTranslation(candidate: Int, index: Int, translated: String): Boolean {
        if (candidate != generation) return false
        val item = items.getOrNull(index) ?: return false
        item.translated = translated
        item.layout = null
        // 블록마다 바로 invalidate 하면 화면 전체(태블릿 3200×2000)를 블록 수만큼 다시 그립니다.
        // 다음 프레임에 한 번만 그리도록 모읍니다(게임과 함께 쓸 때 GPU 부하를 크게 줄입니다).
        postInvalidateOnAnimation()
        return true
    }

    fun clear() {
        if (items.isEmpty()) return
        generation++
        items.clear()
        postInvalidateOnAnimation()
    }

    fun hasTranslations(): Boolean = items.any { it.translated != null }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 회전·창 크기 변경: 캐시한 줄 배치를 버리고 다시 맞춥니다.
        for (item in items) {
            item.layout = null
            item.layoutWidth = 0
            item.layoutHeight = 0
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (items.isEmpty()) return

        getLocationOnScreen(location)
        canvas.save()
        // 윈도우가 (0,0) 이 아닌 곳에 붙어도 화면 좌표 그대로 그리도록 보정합니다.
        canvas.translate(-location[0].toFloat(), -location[1].toFloat())

        try {
            for (item in items) {
                try {
                    drawItem(canvas, item)
                } catch (t: Throwable) {
                    // 한 블록의 계산 오류로 화면 전체를 그리지 못하거나 앱이 죽지 않게 합니다.
                    // (onDraw 에서 예외가 나면 그대로 프로세스 종료입니다.)
                    Log.w(TAG, "번역 블록을 그리지 못했습니다", t)
                }
            }
        } finally {
            canvas.restore()
        }
    }

    private fun drawItem(canvas: Canvas, item: Item) {
        val translated = item.translated ?: return
        if (translated.isBlank()) return
        val rect = item.bounds
        if (rect.width() <= 0 || rect.height() <= 0) return

        val layout = layoutFor(item, rect) ?: return
        if (layout.lines.isEmpty()) return

        boxRect.set(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat())
        canvas.drawRoundRect(boxRect, boxRadius, boxRadius, backgroundPaint)
        canvas.drawRoundRect(boxRect, boxRadius, boxRadius, borderPaint)

        textPaint.textSize = layout.textSizePx
        val metrics = textPaint.fontMetrics
        val blockHeight = layout.lines.size * layout.lineHeightPx
        val top = rect.top + (rect.height() - blockHeight) / 2f
        var baseline = top + (layout.lineHeightPx - (metrics.descent - metrics.ascent)) / 2f - metrics.ascent

        for (line in layout.lines) {
            val width = textPaint.measureText(line)
            val x = rect.left + (rect.width() - width) / 2f
            canvas.drawText(line, x, baseline, textPaint)
            baseline += layout.lineHeightPx
        }
    }

    private fun layoutFor(item: Item, rect: Rect): TextLayout? {
        // 박스가 좁으면 안쪽 여백도 줄여 글자가 들어갈 폭을 최대한 남깁니다.
        val padX = min(padHorizontal, rect.width() * 0.1f)
        val padY = min(padVertical, rect.height() * 0.1f)
        val maxWidth = rect.width() - padX * 2
        val maxHeight = rect.height() - padY * 2
        if (maxWidth <= 2f || maxHeight <= 2f) return null

        val widthKey = maxWidth.toInt()
        val heightKey = maxHeight.toInt()
        val cached = item.layout
        if (cached != null && item.layoutWidth == widthKey && item.layoutHeight == heightKey) {
            return cached
        }

        val translated = item.translated ?: return null
        val layout = fitLayout(translated, maxWidth, maxHeight)
        item.layout = layout
        item.layoutWidth = widthKey
        item.layoutHeight = heightKey
        return layout
    }

    /** 박스에 들어가는 가장 큰 글자 크기를 고르고, 그래도 안 되면 최소 크기에서 말줄임합니다. */
    private fun fitLayout(text: String, maxWidth: Float, maxHeight: Float): TextLayout {
        // 아주 납작한 박스(작은 UI 글자)는 최소 크기까지 더 줄여 박스 안에 맞춥니다.
        val smallest = min(minTextSize, max(6f * density, maxHeight * 0.62f))
        var size = min(maxTextSize, max(smallest, maxHeight * 0.85f))
        while (size >= smallest) {
            val lineHeight = size * 1.16f
            val maxLines = (maxHeight / lineHeight).toInt()
            if (maxLines >= 1) {
                val lines = wrap(text, maxWidth, size)
                if (lines.isNotEmpty() && lines.size <= maxLines) {
                    return TextLayout(lines, size, lineHeight)
                }
            }
            size *= 0.92f
        }

        textPaint.textSize = smallest
        val lineHeight = smallest * 1.16f
        val maxLines = (maxHeight / lineHeight).toInt().coerceAtLeast(1)
        val lines = wrap(text, maxWidth, smallest).toMutableList()
        if (lines.size > maxLines) {
            lines.subList(maxLines, lines.size).clear()
            if (lines.isNotEmpty()) {
                lines[lines.size - 1] = ellipsize(lines[lines.size - 1], maxWidth)
            }
        }
        return TextLayout(lines, smallest, lineHeight)
    }

    /** 공백 단위로 줄을 바꾸고, 폭보다 긴 단어는 글자 단위로 자릅니다. */
    private fun wrap(text: String, maxWidth: Float, size: Float): List<String> {
        textPaint.textSize = size
        val lines = ArrayList<String>()
        for (paragraph in text.split('\n', '\r')) {
            val trimmed = paragraph.trim()
            if (trimmed.isEmpty()) continue
            var current = StringBuilder()
            for (word in trimmed.split(' ')) {
                if (word.isEmpty()) continue
                val candidate = if (current.isEmpty()) word else "$current $word"
                if (textPaint.measureText(candidate) <= maxWidth) {
                    current = StringBuilder(candidate)
                    continue
                }
                if (current.isNotEmpty()) {
                    lines.add(current.toString())
                    current = StringBuilder()
                }
                var rest = word
                while (rest.isNotEmpty()) {
                    val fit = textPaint.breakText(rest, true, maxWidth, null)
                    if (fit <= 0) {
                        // 글자 하나도 안 들어갈 만큼 좁은 박스: 있는 글자를 그대로 그립니다.
                        lines.add(rest)
                        rest = ""
                    } else if (fit >= rest.length) {
                        current = StringBuilder(rest)
                        rest = ""
                    } else {
                        lines.add(rest.substring(0, fit))
                        rest = rest.substring(fit)
                    }
                }
            }
            if (current.isNotEmpty()) lines.add(current.toString())
        }
        return lines
    }

    private fun ellipsize(line: String, maxWidth: Float): String {
        if (textPaint.measureText(line) <= maxWidth) return line
        var end = line.length
        while (end > 0 && textPaint.measureText(line.substring(0, end) + "…") > maxWidth) {
            end--
        }
        return line.substring(0, end).trimEnd() + "…"
    }
}
