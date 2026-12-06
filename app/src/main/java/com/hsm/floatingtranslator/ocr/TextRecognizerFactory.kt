package com.hsm.floatingtranslator.ocr

import android.graphics.Rect
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.hsm.floatingtranslator.access.ScreenBlock
import com.hsm.floatingtranslator.access.ScreenBlockMerger
import com.hsm.floatingtranslator.access.ScreenTextFilter
import com.hsm.floatingtranslator.language.OcrScript
import kotlin.math.roundToInt

/**
 * ML Kit Text Recognition v2 ships one bundled model per script. Pick the recognizer that
 * matches the source language's script; Latin covers English and most European languages.
 */
object TextRecognizerFactory {

    fun create(script: OcrScript): TextRecognizer = when (script) {
        OcrScript.LATIN -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        OcrScript.JAPANESE -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        OcrScript.CHINESE -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        OcrScript.KOREAN -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        OcrScript.DEVANAGARI -> TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
    }

    /**
     * 인식 결과를 **줄 단위 글자 + 화면 좌표**로 돌려줍니다. 제자리 번역에서 OCR 은 노드가
     * 없는 이미지·웹툰·캔버스 글자를 원래 자리에 그리기 위해 쓰입니다.
     *
     * @param scaleX 스크린샷 비트맵 → 화면 좌표 배율(보통 1.0)
     * @param scaleY 스크린샷 비트맵 → 화면 좌표 배율(보통 1.0)
     */
    fun extractBlocks(
        result: Text,
        scaleX: Float,
        scaleY: Float,
        screen: Rect,
        contentTop: Int,
        contentBottom: Int,
        minSizePx: Int
    ): List<ScreenBlock> {
        val blocks = ArrayList<ScreenBlock>()
        for (block in result.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val text = line.text.trim()
                if (text.isEmpty()) continue

                val rect = Rect(
                    (box.left * scaleX).roundToInt(),
                    (box.top * scaleY).roundToInt(),
                    (box.right * scaleX).roundToInt(),
                    (box.bottom * scaleY).roundToInt()
                )
                if (rect.width() < minSizePx || rect.height() < minSizePx) continue
                if (rect.bottom <= contentTop || rect.top >= contentBottom) continue
                if (!Rect.intersects(rect, screen)) continue
                if (!rect.intersect(screen)) continue

                val cleaned = ScreenTextFilter.cleanLine(text)
                if (cleaned.length < ScreenTextFilter.MIN_LINE_LENGTH) continue
                if (ScreenTextFilter.looksLikeUrl(cleaned)) continue
                if (!ScreenTextFilter.isTranslatable(cleaned)) continue

                blocks.add(ScreenBlock(cleaned, rect, ScreenBlock.Source.OCR))
            }
        }
        return ScreenBlockMerger.dedupe(blocks)
    }
}
