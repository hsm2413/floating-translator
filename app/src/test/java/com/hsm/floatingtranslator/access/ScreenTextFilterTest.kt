package com.hsm.floatingtranslator.access

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 화면 글자 필터 — 번역할 블록 고르기(순수 로직). */
class ScreenTextFilterTest {

    @Test
    fun koreanUiIsNotTranslated() {
        assertFalse(ScreenTextFilter.isTranslatable("설정"))
        assertFalse(ScreenTextFilter.isTranslatable("플로팅 번역을 껐어요"))
    }

    @Test
    fun foreignTextIsTranslated() {
        assertTrue(ScreenTextFilter.isTranslatable("Settings"))
        assertTrue(ScreenTextFilter.isTranslatable("ゲームを開始"))
        assertTrue(ScreenTextFilter.isTranslatable("开始游戏"))
    }

    @Test
    fun numbersAndSymbolsAreNotTranslated() {
        assertFalse(ScreenTextFilter.isTranslatable("12:34"))
        assertFalse(ScreenTextFilter.isTranslatable("1,234"))
        assertFalse(ScreenTextFilter.isTranslatable("| → •"))
    }

    @Test
    fun mixedLineWithMostlyKoreanIsNotTranslated() {
        // 한글 비율이 40% 를 넘으면 이미 한국어 UI 로 봅니다.
        // "게임 레벨 Level" → 글자 9개 중 한글 4개(0.44)
        assertFalse(ScreenTextFilter.isTranslatable("게임 레벨 Level"))
        // 한글 비율이 40% 미만이면 번역합니다(영어 위주 문장).
        assertTrue(ScreenTextFilter.isTranslatable("Level up 레벨업"))
    }

    @Test
    fun urlBarNodesAreRejected() {
        assertTrue(ScreenTextFilter.isUrlBarId("com.android.chrome:id/url_bar"))
        assertTrue(ScreenTextFilter.isUrlBarId("omnibox"))
        assertFalse(ScreenTextFilter.isUrlBarId("com.game:id/score_text"))
        assertFalse(ScreenTextFilter.isUrlBarId(null))
    }

    @Test
    fun urlsAreNotTranslated() {
        assertTrue(ScreenTextFilter.looksLikeUrl("https://example.com/path"))
        assertTrue(ScreenTextFilter.looksLikeUrl("aje.com/kor?utm_term=abc"))
        assertTrue(ScreenTextFilter.looksLikeUrl("item?id=1&gclid=abc"))
    }

    @Test
    fun normalSentencesAreNotUrls() {
        assertFalse(ScreenTextFilter.looksLikeUrl("Tap to start the game"))
        assertFalse(ScreenTextFilter.looksLikeUrl("Score"))
    }

    @Test
    fun cleanLineDropsSymbolOnlyAndRepeatedTokens() {
        assertEquals("Level up", ScreenTextFilter.cleanLine("Level  |  up"))
        assertEquals("꺼짐", ScreenTextFilter.cleanLine("꺼짐 꺼짐 꺼짐"))
        assertEquals("", ScreenTextFilter.cleanLine(" | • → "))
    }

    @Test
    fun similarityDetectsSameScreen() {
        assertEquals(1f, ScreenTextFilter.similarity("Play now", "Play now"), 0.0001f)
        assertTrue(
            ScreenTextFilter.similarity(
                "Play now and win coins",
                "Play now and win rewards"
            ) >= 0.4f
        )
        assertEquals(0f, ScreenTextFilter.similarity("", "Play now"), 0.0001f)
    }

    @Test
    fun normalizeCollapsesWhitespace() {
        assertEquals("a b c", ScreenTextReader.normalize("  a\n b\t\tc "))
    }

    @Test
    fun hangulDetectionCoversJamoAndSyllables() {
        assertTrue(ScreenTextFilter.isHangul('한'))
        assertTrue(ScreenTextFilter.isHangul('ㄱ'))
        assertFalse(ScreenTextFilter.isHangul('A'))
    }
}
