package com.hsm.floatingtranslator.translation.online

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 온라인 번역의 **요청 묶음·구분자 처리**를 확인합니다 (v3.1.0).
 *
 * 화면 전체(최대 90블록)를 한 요청에 묶어 보내되, 구분자가 사라진 묶음은 개별 번역으로
 * 폴백해야 하므로, 그 판단 근거인 [GoogleTranslateProtocol.splitBatch] 를 집중적으로 봅니다.
 */
class GoogleTranslateProtocolTest {

    // ------------------------------------------------------------------ 언어 코드 변환

    @Test
    fun mlKitLanguageTagsMapToGoogleCodes() {
        // ML Kit TranslateLanguage 값 14개 + 한국어. 중국어만 코드가 다릅니다.
        val expected = mapOf(
            "en" to "en",
            "ja" to "ja",
            "zh" to "zh-CN",
            "es" to "es",
            "fr" to "fr",
            "de" to "de",
            "it" to "it",
            "pt" to "pt",
            "vi" to "vi",
            "id" to "id",
            "tr" to "tr",
            "nl" to "nl",
            "pl" to "pl",
            "hi" to "hi",
            "ko" to "ko"
        )
        expected.forEach { (tag, code) ->
            assertEquals("$tag → $code", code, GoogleTranslateProtocol.googleCode(tag))
        }
    }

    @Test
    fun languageCodesAreNormalizedBeforeMapping() {
        assertEquals("zh-CN", GoogleTranslateProtocol.googleCode(" zh "))
        assertEquals("zh-CN", GoogleTranslateProtocol.googleCode("ZH-CN"))
        assertEquals("zh-TW", GoogleTranslateProtocol.googleCode("zh-TW"))
        assertEquals("auto", GoogleTranslateProtocol.googleCode(""))
    }

    // ------------------------------------------------------------------ 요청 URL

    @Test
    fun requestUrlCarriesEveryParameterTheEndpointNeeds() {
        val url = GoogleTranslateProtocol.requestUrl("Hello world", "en", "ko")
        assertTrue(url.startsWith(GoogleTranslateProtocol.ENDPOINT))
        assertTrue(url.contains("client=gtx"))
        assertTrue(url.contains("sl=en"))
        assertTrue(url.contains("tl=ko"))
        assertTrue(url.contains("dt=t"))
        assertTrue(url.contains("q=Hello+world"))
    }

    @Test
    fun koreanAndChineseTextIsPercentEncoded() {
        val url = GoogleTranslateProtocol.requestUrl("안녕하세요", "ko", "en")
        assertTrue(url, url.contains("q=%EC%95%88%EB%85%95%ED%95%98%EC%84%B8%EC%9A%94"))
    }

    @Test
    fun targetIsTranslatedThroughTheSameMapping() {
        val url = GoogleTranslateProtocol.requestUrl("hi", "zh", "ko")
        assertTrue(url.contains("sl=zh-CN"))
        assertTrue(url.contains("tl=ko"))
    }

    // ------------------------------------------------------------------ 묶음 텍스트

    @Test
    fun batchTextPutsASeparatorBetweenBlocksOnly() {
        val joined = GoogleTranslateProtocol.batchText(listOf("A", "B", "C"))
        assertEquals("A\n[[PKT1]]\nB\n[[PKT2]]\nC", joined)
    }

    @Test
    fun singleBlockNeedsNoSeparator() {
        assertEquals("only", GoogleTranslateProtocol.batchText(listOf("only")))
    }

    // ------------------------------------------------------------------ 구분자로 되돌리기

    @Test
    fun splitBatchRestoresEveryBlock() {
        val translated = "가\n[[PKT1]]\n나\n[[PKT2]]\n다"
        assertEquals(listOf("가", "나", "다"), GoogleTranslateProtocol.splitBatch(translated, 3))
    }

    @Test
    fun splitBatchHandlesSpacingAndFullWidthDigits() {
        // 번역기가 대괄호 사이에 공백을 넣거나 숫자를 전각으로 바꿔도 받아 줍니다.
        val translated = "가\n[ [ PKT １ ] ]\n나\n[[PKT２]]\n다"
        assertEquals(listOf("가", "나", "다"), GoogleTranslateProtocol.splitBatch(translated, 3))
    }

    @Test
    fun splitBatchAcceptsLowercaseMarkers() {
        val translated = "가\n[[pkt1]]\n나"
        assertEquals(listOf("가", "나"), GoogleTranslateProtocol.splitBatch(translated, 2))
    }

    @Test
    fun splitBatchKeepsTextBeforeTheFirstMarkerAsBlockZero() {
        val translated = "머리말 가\n[[PKT1]]\n나"
        assertEquals(
            listOf("머리말 가", "나"),
            GoogleTranslateProtocol.splitBatch(translated, 2)
        )
    }

    @Test
    fun splitBatchTrimsOnlyTheBlockBoundaries() {
        val translated = "  가  \n[[PKT1]]\n  나  "
        assertEquals(listOf("가", "나"), GoogleTranslateProtocol.splitBatch(translated, 2))
    }

    @Test
    fun singleBlockSkipsMarkerHandling() {
        assertEquals(listOf("번역문"), GoogleTranslateProtocol.splitBatch("번역문", 1))
        assertEquals(emptyList<String>(), GoogleTranslateProtocol.splitBatch("번역문", 0))
    }

    @Test
    fun missingSeparatorFallsBackToNull() {
        // 번역기가 구분자를 지워 버린 경우 → 개별 번역으로 폴백해야 합니다.
        assertNull(GoogleTranslateProtocol.splitBatch("가 나 다", 3))
        assertNull(GoogleTranslateProtocol.splitBatch("가\n[[PKT1]]\n나", 3))
    }

    @Test
    fun duplicatedOrOutOfRangeMarkerFallsBackToNull() {
        assertNull(GoogleTranslateProtocol.splitBatch("가\n[[PKT1]]\n나\n[[PKT1]]\n다", 3))
        assertNull(GoogleTranslateProtocol.splitBatch("가\n[[PKT7]]\n나", 2))
    }

    @Test
    fun batchTextRoundTripsThroughSplit() {
        val texts = (0 until 12).map { "블록 $it 문장" }
        val translated = GoogleTranslateProtocol.batchText(texts)
        assertEquals(texts, GoogleTranslateProtocol.splitBatch(translated, texts.size))
    }

    // ------------------------------------------------------------------ 묶음 나누기

    @Test
    fun chunksRespectTheBlockLimit() {
        val texts = (0 until 25).map { "t$it" }
        val chunks = GoogleTranslateProtocol.planChunks(texts, maxBlocks = 18, maxChars = 10_000)
        assertEquals(2, chunks.size)
        assertEquals(18, chunks[0].size)
        assertEquals(listOf(18, 19, 20, 21, 22, 23, 24), chunks[1])
    }

    @Test
    fun chunksRespectTheCharacterLimit() {
        // 40자 블록 3개 → 600자 묶음에서는 한 묶음에 15개까지만.
        val texts = List(20) { "가".repeat(40) }
        val chunks = GoogleTranslateProtocol.planChunks(texts, maxBlocks = 99, maxChars = 600)
        assertEquals(2, chunks.size)
        assertEquals(15, chunks[0].size)
        assertEquals(5, chunks[1].size)
    }

    @Test
    fun aSingleLongBlockStillGetsItsOwnChunk() {
        val texts = listOf("가".repeat(5_000), "짧음")
        val chunks = GoogleTranslateProtocol.planChunks(texts, maxBlocks = 18, maxChars = 600)
        assertEquals(listOf(listOf(0), listOf(1)), chunks)
    }

    @Test
    fun everyBlockIsPlannedExactlyOnceAndInOrder() {
        val texts = (0 until 90).map { "block $it" }
        val chunks = GoogleTranslateProtocol.planChunks(texts)
        assertEquals(texts.indices.toList(), chunks.flatten())
        chunks.forEach { chunk ->
            assertTrue("빈 묶음은 없습니다", chunk.isNotEmpty())
            assertTrue("블록 상한 초과", chunk.size <= GoogleTranslateProtocol.DEFAULT_MAX_BLOCKS)
        }
    }

    @Test
    fun emptyInputPlansNoChunks() {
        assertEquals(emptyList<List<Int>>(), GoogleTranslateProtocol.planChunks(emptyList()))
    }

    @Test
    fun zeroLimitsStillMakeProgress() {
        val chunks = GoogleTranslateProtocol.planChunks(listOf("a", "b"), maxBlocks = 0, maxChars = 0)
        assertEquals(listOf(listOf(0), listOf(1)), chunks)
    }
}
