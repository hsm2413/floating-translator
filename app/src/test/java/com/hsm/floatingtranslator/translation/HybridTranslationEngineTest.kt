package com.hsm.floatingtranslator.translation

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 하이브리드 엔진 확인 (v3.1.0).
 *
 * 핵심은 **모델이 없으면 다운로드를 기다리지 않고 온라인으로 간다**는 것과, 고른 쪽이 실패하면
 * 다른 쪽으로 한 번 더 시도해 화면이 비지 않게 하는 것입니다.
 */
class HybridTranslationEngineTest {

    /** 호출 기록을 남기는 가짜 엔진. */
    private class FakeEngine(
        private val name: String,
        var modelReady: Boolean,
        private val readyAfterDownload: Boolean = true,
        private val resultBuilder: (String) -> String? = { "$name:$it" }
    ) : TranslationEngine {

        var modelChecks = 0
        var batchCalls = 0
        val requested = mutableListOf<String>()

        override suspend fun isModelDownloaded(sourceLanguage: String, targetLanguage: String): Boolean {
            modelChecks++
            return modelReady
        }

        override suspend fun downloadModel(
            sourceLanguage: String,
            targetLanguage: String
        ): Result<Unit> {
            modelReady = readyAfterDownload
            return Result.success(Unit)
        }

        override suspend fun translate(
            text: String,
            sourceLanguage: String,
            targetLanguage: String
        ): Result<String> = translateBatch(listOf(text), sourceLanguage, targetLanguage).first()

        override suspend fun translateBatch(
            texts: List<String>,
            sourceLanguage: String,
            targetLanguage: String,
            onChunk: (suspend (indices: List<Int>, results: List<Result<String>>) -> Unit)?
        ): List<Result<String>> {
            batchCalls++
            requested.addAll(texts)
            val results = texts.map { text ->
                resultBuilder(text)?.let { Result.success(it) }
                    ?: Result.failure(IllegalStateException("$name 실패"))
            }
            onChunk?.invoke(texts.indices.toList(), results)
            return results
        }
    }

    @Test
    fun withoutAModelItUsesOnlineWithoutWaitingForADownload() = runBlocking {
        val offline = FakeEngine("기기안", modelReady = false)
        val online = FakeEngine("온라인", modelReady = true)
        val engine = HybridTranslationEngine(offline = offline, online = online)

        val results = engine.translateBatch(listOf("하나", "둘"), "en", "ko")

        assertEquals(0, offline.batchCalls)
        assertEquals("모델 확인은 한 번", 1, offline.modelChecks)
        assertFalse("다운로드를 시도해 준비 상태가 되지 않습니다", offline.modelReady)
        assertEquals(listOf("온라인:하나", "온라인:둘"), results.map { it.getOrNull() })
    }

    @Test
    fun withAModelItStaysOnDevice() = runBlocking {
        val offline = FakeEngine("기기안", modelReady = true)
        val online = FakeEngine("온라인", modelReady = true)
        val engine = HybridTranslationEngine(offline = offline, online = online)

        val results = engine.translateBatch(listOf("하나"), "en", "ko")

        assertEquals(listOf("기기안:하나"), results.map { it.getOrNull() })
        assertEquals("온라인은 부르지 않습니다", 0, online.batchCalls)
    }

    @Test
    fun blocksThatFailOnDeviceAreFilledOnline() = runBlocking {
        val offline = FakeEngine("기기안", modelReady = true) { text ->
            if (text == "실패") null else "기기안:$text"
        }
        val online = FakeEngine("온라인", modelReady = true)
        val engine = HybridTranslationEngine(offline = offline, online = online)

        val results = engine.translateBatch(listOf("좋아", "실패", "좋아2"), "en", "ko")

        assertEquals(
            listOf("기기안:좋아", "온라인:실패", "기기안:좋아2"),
            results.map { it.getOrNull() }
        )
        assertEquals("실패한 블록만 온라인으로", listOf("실패"), online.requested)
    }

    @Test
    fun progressiveChunksReachTheScreen() = runBlocking {
        val offline = FakeEngine("기기안", modelReady = false)
        val online = FakeEngine("온라인", modelReady = true)
        val engine = HybridTranslationEngine(offline, online)
        val reported = mutableListOf<List<Int>>()

        engine.translateBatch(listOf("하나", "둘"), "en", "ko") { indices, results ->
            reported.add(indices)
            assertEquals(indices.size, results.size)
        }

        assertEquals(1, reported.size)
        assertEquals(listOf(0, 1), reported.first())
    }

    @Test
    fun modelStateIsCachedForAMinute() = runBlocking {
        var now = 1_000L
        val offline = FakeEngine("기기안", modelReady = false)
        val online = FakeEngine("온라인", modelReady = true)
        val engine = HybridTranslationEngine(offline, online) { now }

        engine.isModelDownloaded("en", "ko")
        engine.isModelDownloaded("en", "ko")
        assertEquals("같은 언어 쌍은 한 번만 확인", 1, offline.modelChecks)

        now += 61_000L
        engine.isModelDownloaded("en", "ko")
        assertEquals("1분이 지나면 다시 확인", 2, offline.modelChecks)

        engine.isModelDownloaded("ja", "ko")
        assertEquals("언어가 바뀌면 다시 확인", 3, offline.modelChecks)
    }

    @Test
    fun aSuccessfulDownloadFlipsTheEngineToOffline() = runBlocking {
        var now = 0L
        val offline = FakeEngine("기기안", modelReady = false)
        val online = FakeEngine("온라인", modelReady = true)
        val engine = HybridTranslationEngine(offline, online) { now }

        assertFalse(engine.isModelDownloaded("en", "ko"))
        assertEquals(Result.success(Unit), engine.downloadModel("en", "ko"))
        assertTrue("받은 뒤에는 캐시도 갱신", engine.isModelDownloaded("en", "ko"))

        now += 1_000L
        val results = engine.translateBatch(listOf("하나"), "en", "ko")
        assertEquals(listOf("기기안:하나"), results.map { it.getOrNull() })
    }

    @Test
    fun emptyInputNeedsNoEngine() = runBlocking {
        val offline = FakeEngine("기기안", modelReady = true)
        val online = FakeEngine("온라인", modelReady = true)
        val engine = HybridTranslationEngine(offline, online)

        assertEquals(emptyList<Result<String>>(), engine.translateBatch(emptyList(), "en", "ko"))
    }

    @Test
    fun singleTranslateGoesThroughTheSameDecision() = runBlocking {
        val offline = FakeEngine("기기안", modelReady = false)
        val online = FakeEngine("온라인", modelReady = true)
        val engine = HybridTranslationEngine(offline, online)

        assertEquals("온라인:하나", engine.translate("하나", "en", "ko").getOrNull())
    }
}
