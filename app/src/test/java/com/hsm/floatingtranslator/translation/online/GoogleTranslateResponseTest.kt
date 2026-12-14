package com.hsm.floatingtranslator.translation.online

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `translate_a/single` 응답 파서 확인 (v3.1.0).
 *
 * 실제 응답은 두 모양이 있습니다. 기본(`dt=t`)은 중첩 배열, `dj=1` 은 `sentences` 객체입니다.
 * 어느 쪽이 와도 문장 조각을 **순서대로 이어 붙여** 전체 번역문을 만들어야 합니다.
 */
class GoogleTranslateResponseTest {

    @Test
    fun readsTheNestedArrayResponse() {
        val body = """[[["안녕하세요 세계","Hello world",null,null,10]],null,"en"]"""
        assertEquals("안녕하세요 세계", GoogleTranslateResponse.parse(body))
    }

    @Test
    fun joinsEverySentencePieceInOrder() {
        val body = """[[["안녕하세요. ","Hello. ",null,null,10],["반갑습니다.","Nice to meet you.",null,null,10]],null,"en"]"""
        assertEquals("안녕하세요. 반갑습니다.", GoogleTranslateResponse.parse(body))
    }

    @Test
    fun keepsLineBreaksThatSeparateBlocks() {
        val body = """[[["가\n","A\n",null,null,10],["[[PKT1]]\n","[[PKT1]]\n",null,null,10],["나","B",null,null,10]],null,"en"]"""
        val parsed = GoogleTranslateResponse.parse(body)
        assertEquals("가\n[[PKT1]]\n나", parsed)
        assertEquals(listOf("가", "나"), GoogleTranslateProtocol.splitBatch(parsed!!, 2))
    }

    @Test
    fun readsTheSentencesObjectResponse() {
        val body = """{"sentences":[{"trans":"안녕하세요","orig":"Hello"},{"trans":" 세계","orig":" world"}],"src":"en"}"""
        assertEquals("안녕하세요 세계", GoogleTranslateResponse.parse(body))
    }

    @Test
    fun decodesEscapedCharacters() {
        val body = """[[["따옴표 \"와 역슬래시 \\ 그리고 줄바꿈\n","x",null,null,10]],null,"en"]"""
        assertEquals("따옴표 \"와 역슬래시 \\ 그리고 줄바꿈\n", GoogleTranslateResponse.parse(body))
    }

    @Test
    fun unicodeEscapesAreDecoded() {
        val body = """[[["\uc548\ub155","Hello",null,null,10]],null,"en"]"""
        assertEquals("안녕", GoogleTranslateResponse.parse(body))
    }

    @Test
    fun emptySegmentsAreSkipped() {
        val body = """[[["",null,null,null,10],["번역",null,null,null,10]],null,"en"]"""
        assertEquals("번역", GoogleTranslateResponse.parse(body))
    }

    @Test
    fun htmlErrorPageIsNotATranslation() {
        val body = "<html><head><title>Sorry...</title></head><body>blocked</body></html>"
        assertNull(GoogleTranslateResponse.parse(body))
    }

    @Test
    fun emptyOrBrokenBodiesReturnNull() {
        assertNull(GoogleTranslateResponse.parse(null))
        assertNull(GoogleTranslateResponse.parse(""))
        assertNull(GoogleTranslateResponse.parse("   "))
        assertNull(GoogleTranslateResponse.parse("[["))
        assertNull(GoogleTranslateResponse.parse("""{"sentences":"nope"}"""))
        assertNull(GoogleTranslateResponse.parse("""[[],[],null]"""))
    }

    @Test
    fun whitespaceAroundTheBodyIsIgnored() {
        val body = "\n  [[[\"번역\",\"t\",null,null,10]],null,\"en\"]\n"
        assertEquals("번역", GoogleTranslateResponse.parse(body))
    }
}
