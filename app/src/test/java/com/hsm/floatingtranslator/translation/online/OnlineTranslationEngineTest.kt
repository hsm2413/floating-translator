package com.hsm.floatingtranslator.translation.online

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.URLDecoder

/**
 * 온라인 엔진의 **묶음 요청·폴백** 동작을 가짜 네트워크로 확인합니다 (v3.1.0).
 *
 * 실제 HTTP 를 쓰지 않고 [OnlineTranslateFetcher] 구현만 바꿔 끼워, "블록 90개를 몇 번의
 * 요청으로 보내는지", "구분자가 깨졌을 때 개별 번역으로 돌아가는지"를 결정적으로 봅니다.
 */
class OnlineTranslationEngineTest {

    // ------------------------------------------------------------------ 가짜 번역기

    /** 구분자를 그대로 유지하며 각 줄 앞에 "역:" 을 붙이는 가짜 번역기. */
    private class FakeTranslateFetcher(
        private val keepSeparators: Boolean = true,
        private val failWhen: (String) -> Boolean = { false }
    ) : OnlineTranslateFetcher {

        val urls = mutableListOf<String>()

        override suspend fun get(url: String): String {
            urls.add(url)
            if (failWhen(url)) throw IOException("가짜 네트워크 오류")
            val query = URLDecoder.decode(url.substringAfter("&q="), "UTF-8")
            val lines = query.split("\n").filter { keepSeparators || !it.startsWith("[[PKT") }
            val segments = lines.joinToString(",") { line ->
                val translated = if (line.startsWith("[[PKT")) line else "역:$line"
                """["${escape(translated)}","${escape(line)}",null,null,10]"""
            }
            return """[[$segments],null,"en"]"""
        }

        private fun escape(text: String): String = text
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
    }

    private fun engine(fetcher: OnlineTranslateFetcher) =
        OnlineTranslationEngine(fetcher = fetcher)

    private fun engineWithGuard(fetcher: OnlineTranslateFetcher, guard: OnlineRequestGuard) =
        OnlineTranslationEngine(fetcher = fetcher, guard = guard)

    /** 항상 차단 페이지를 돌려주는 서버. */
    private class BlockingFetcher(private val body: String) : OnlineTranslateFetcher {
        var calls = 0
        override suspend fun get(url: String): String {
            calls++
            return body
        }
    }

    /** 항상 지정한 예외를 던지는 서버(429 등). */
    private class FailingFetcher(private val error: Throwable) : OnlineTranslateFetcher {
        var calls = 0
        override suspend fun get(url: String): String {
            calls++
            throw error
        }
    }

    private fun texts(count: Int, length: Int = 5): List<String> =
        (0 until count).map { "b$it".padEnd(length, 'x') }

    // ------------------------------------------------------------------ 묶음 요청

    @Test
    fun twentyFiveBlocksAreSentInTwoRequests() = runBlocking {
        val fetcher = FakeTranslateFetcher()
        val input = texts(25)

        val results = engine(fetcher).translateBatch(input, "en", "ko")

        assertEquals("블록 상한(18)마다 한 요청", 2, fetcher.urls.size)
        assertEquals(input.size, results.size)
        input.forEachIndexed { index, text ->
            assertEquals("역:$text", results[index].getOrNull())
        }
    }

    @Test
    fun longBlocksAreChunkedByCharacterCount() = runBlocking {
        val fetcher = FakeTranslateFetcher()
        val input = List(20) { "가".repeat(40) + "$it" }

        val results = engine(fetcher).translateBatch(input, "en", "ko")

        assertEquals("600자 상한(41자 × 14) → 14개 + 6개", 2, fetcher.urls.size)
        assertEquals(input.size, results.size)
        results.forEach { assertTrue(it.isSuccess) }
    }

    @Test
    fun requestUsesTheSelectedLanguagesAndOneHundredBlocksStayUnderSixRequests() = runBlocking {
        val fetcher = FakeTranslateFetcher()
        val input = texts(90)

        val results = engine(fetcher).translateBatch(input, "ja", "ko")

        assertEquals(5, fetcher.urls.size)
        assertTrue(fetcher.urls.first().contains("sl=ja"))
        assertTrue(fetcher.urls.first().contains("tl=ko"))
        assertEquals(90, results.count { it.isSuccess })
    }

    @Test
    fun resultsKeepTheInputOrder() = runBlocking {
        val fetcher = FakeTranslateFetcher()
        val input = listOf("하나", "둘", "셋", "넷")

        val results = engine(fetcher).translateBatch(input, "ko", "en")

        assertEquals(listOf("역:하나", "역:둘", "역:셋", "역:넷"), results.map { it.getOrNull() })
    }

    // ------------------------------------------------------------------ 폴백

    @Test
    fun lostSeparatorsFallBackToIndividualRequests() = runBlocking {
        val fetcher = FakeTranslateFetcher(keepSeparators = false)
        val input = listOf("하나", "둘", "셋")

        val results = engine(fetcher).translateBatch(input, "ko", "en")

        // 묶음 요청 1번 + 개별 3번
        assertEquals(4, fetcher.urls.size)
        assertEquals(listOf("역:하나", "역:둘", "역:셋"), results.map { it.getOrNull() })
    }

    @Test
    fun aFailedBatchRequestFallsBackToIndividualRequests() = runBlocking {
        // 구분자가 든 묶음 요청만 실패하게 만듭니다.
        val fetcher = FakeTranslateFetcher(
            failWhen = { url -> url.contains("%5B%5BPKT") || url.contains("[[PKT") }
        )
        val input = listOf("하나", "둘")

        val results = engine(fetcher).translateBatch(input, "ko", "en")

        assertEquals(3, fetcher.urls.size)
        assertEquals(listOf("역:하나", "역:둘"), results.map { it.getOrNull() })
    }

    @Test
    fun everyBlockFailsWhenTheNetworkIsDown() = runBlocking {
        val fetcher = FakeTranslateFetcher(failWhen = { true })
        val input = listOf("하나", "둘")

        val results = engine(fetcher).translateBatch(input, "ko", "en")

        assertEquals(input.size, results.size)
        assertTrue(results.all { it.isFailure })
        assertTrue("네트워크 실패로 판단", results.all { isNetworkFailure(it.exceptionOrNull()) })
    }

    @Test
    fun blankBlocksAreTranslatedWithoutARequest() = runBlocking {
        val fetcher = FakeTranslateFetcher()

        val results = engine(fetcher).translateBatch(listOf("  ", "하나"), "ko", "en")

        assertEquals(1, fetcher.urls.size)
        assertEquals("", results[0].getOrNull())
        assertEquals("역:하나", results[1].getOrNull())
    }

    /**
     * 90블록처럼 많은 화면도 앞 묶음부터 화면에 뜨도록, 묶음마다 콜백이 와야 합니다.
     * (전체가 끝나야 한 번만 오면 사용자는 계속 로딩으로 보게 됩니다.)
     */
    @Test
    fun eachChunkIsReportedAsSoonAsItIsTranslated() = runBlocking {
        val fetcher = FakeTranslateFetcher()
        val reported = mutableListOf<List<Int>>()

        engine(fetcher).translateBatch(texts(25), "en", "ko") { indices, results ->
            reported.add(indices)
            assertEquals(indices.size, results.size)
        }

        assertEquals(2, reported.size)
        assertEquals((0 until 18).toList(), reported[0])
        assertEquals((18 until 25).toList(), reported[1])
    }

    /**
     * 가짜 응답의 조각들을 합친 결과가 구분자를 그대로 유지하는지(엔진이 조각을 이어 붙이는지)
     * 확인합니다. 응답 파서·구분자 복원이 함께 맞물려야 성립합니다.
     */
    @Test
    fun concatenatedSegmentsKeepBlockBoundaries() = runBlocking {
        val fetcher = FakeTranslateFetcher()
        val input = (0 until 18).map { "줄$it" }

        val results = engine(fetcher).translateBatch(input, "ko", "en")

        assertEquals(1, fetcher.urls.size)
        assertEquals(input.map { "역:$it" }, results.map { it.getOrNull() })
    }

    // ------------------------------------------------------------------ 서버 거부 시 물러서기

    @Test
    fun aBlockPageStopsFurtherRequestsForTheCooldown() = runBlocking {
        val fetcher = BlockingFetcher("<html><title>Sorry...</title>automated queries</html>")
        var now = 0L
        val guard = OnlineRequestGuard(clock = { now }, cooldownMs = 60_000L)

        val results = engineWithGuard(fetcher, guard).translateBatch(texts(90), "en", "ko")

        assertEquals("차단을 본 즉시 멈춥니다(나머지 4묶음은 보내지 않음)", 1, fetcher.calls)
        assertTrue(results.all { it.isFailure })
        assertTrue(
            results.first().exceptionOrNull()?.message?.contains("제한") == true
        )

        now += 60_000L
        engineWithGuard(fetcher, guard).translateBatch(texts(3), "en", "ko")
        assertTrue("쉰 뒤에는 다시 시도합니다", fetcher.calls > 1)
    }

    @Test
    fun httpRateLimitIsTreatedAsABlock() = runBlocking {
        val fetcher = FailingFetcher(
            OnlineTranslationException("온라인 번역 응답 오류(HTTP 429)", statusCode = 429)
        )
        val guard = OnlineRequestGuard(clock = { 0L }, cooldownMs = 60_000L)

        val results = engineWithGuard(fetcher, guard).translateBatch(texts(90), "en", "ko")

        assertEquals("429 한 번이면 개별 폴백도 하지 않습니다", 1, fetcher.calls)
        assertTrue(results.all { it.isFailure })
    }

    @Test
    fun aPlainNetworkErrorStillFallsBackInsteadOfBackingOff() = runBlocking {
        val fetcher = FailingFetcher(IOException("연결 실패"))
        val guard = OnlineRequestGuard(clock = { 0L }, cooldownMs = 60_000L)

        val results = engineWithGuard(fetcher, guard).translateBatch(listOf("하나", "둘"), "en", "ko")

        assertEquals("묶음 1 + 개별 2", 3, fetcher.calls)
        assertTrue(results.all { it.isFailure })
        assertTrue("일반 네트워크 오류는 쉬지 않습니다", !guard.isBlocked())
    }
}
