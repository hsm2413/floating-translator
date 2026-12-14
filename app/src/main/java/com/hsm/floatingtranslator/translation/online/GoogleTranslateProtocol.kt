package com.hsm.floatingtranslator.translation.online

import java.net.URLEncoder

/**
 * 구글 번역 웹 엔드포인트(`translate_a/single`)의 **요청 형식·배치 구분자 규칙** (v3.1.0).
 *
 * 화면 하나에는 블록이 최대 90개까지 있습니다. 블록마다 HTTP 요청을 보내면 90번 왕복해야 해서
 * 몇 초씩 걸리고 레이트 리밋에 걸립니다. 그래서 블록 여러 개를 **고유 구분자**로 이어 붙여
 * 한 번에 보내고, 응답을 구분자로 다시 잘라 블록별 번역문을 얻습니다.
 *
 * 구분자는 `[[PKT1]]` 처럼 대괄호+영문+숫자로 만듭니다. 번역기가 줄을 나눠 처리해도 이 토큰은
 * 그대로 남는 편이고(대소문자·공백·전각 숫자가 바뀌어도 [splitBatch] 가 받아 줍니다),
 * 혹시 하나라도 사라지면 `null` 을 돌려 **그 묶음만 개별 번역으로 폴백**합니다.
 *
 * 안드로이드 API를 쓰지 않는 순수 로직이라 JVM 단위 테스트로 그대로 확인합니다.
 */
object GoogleTranslateProtocol {

    /** 구글 번역 웹 엔드포인트. */
    const val ENDPOINT = "https://translate.googleapis.com/translate_a/single"

    /** 한 번의 요청에 묶는 블록 수 상한. */
    const val DEFAULT_MAX_BLOCKS = 18

    /**
     * 한 번의 요청에 묶는 글자 수 상한.
     *
     * URL 은 `q=` 를 퍼센트 인코딩해 붙입니다. 한글·일본어·중국어는 글자당 9바이트까지 늘어나므로
     * 600자를 넘기지 않게 잡아 URL 길이(약 5.4KB)를 안전한 범위에 둡니다.
     */
    const val DEFAULT_MAX_CHARS = 600

    /** 블록 사이에 넣는 구분자. 앞뒤 줄바꿈으로 한 줄을 통째로 차지하게 합니다. */
    fun separator(index: Int): String = "\n[[PKT$index]]\n"

    /** 구분자 하나를 찾는 정규식(대소문자·공백·전각 숫자 허용). */
    private val MARKER = Regex("\\[\\s*\\[\\s*P\\s*K\\s*T\\s*([0-9０-９]{1,3})\\s*]\\s*]", RegexOption.IGNORE_CASE)

    /**
     * ML Kit 언어 태그를 구글 번역 언어 코드로 바꿉니다.
     *
     * ML Kit `TranslateLanguage.CHINESE` 는 `"zh"` 인데, 구글 번역은 간체를 `"zh-CN"` 으로
     * 받습니다(`"zh"` 도 같게 처리되지만 명시하는 편이 안전합니다). 나머지 13개 언어
     * (`en`, `ja`, `es`, `fr`, `de`, `it`, `pt`, `vi`, `id`, `tr`, `nl`, `pl`, `hi`)와
     * 한국어(`ko`)는 코드가 같습니다.
     */
    fun googleCode(languageTag: String): String = when (val tag = languageTag.trim().lowercase()) {
        "zh", "zh-cn", "zh-hans" -> "zh-CN"
        "zh-tw", "zh-hant" -> "zh-TW"
        "" -> "auto"
        else -> tag
    }

    /** `q` 값을 URL 쿼리에 넣을 수 있게 인코딩합니다(UTF-8). */
    fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    /** 한 번의 요청 URL 을 만듭니다. */
    fun requestUrl(
        text: String,
        sourceLanguage: String,
        targetLanguage: String,
        endpoint: String = ENDPOINT
    ): String = buildString {
        append(endpoint)
        append("?client=gtx")
        append("&sl=").append(encode(googleCode(sourceLanguage)))
        append("&tl=").append(encode(googleCode(targetLanguage)))
        append("&dt=t")
        append("&q=").append(encode(text))
    }

    /**
     * 블록들을 구분자로 이어 한 덩어리 텍스트로 만듭니다.
     *
     * 첫 블록 앞에는 구분자를 넣지 않습니다(0번은 "첫 구분자 앞"이 곧 0번 블록).
     */
    fun batchText(texts: List<String>): String = buildString {
        texts.forEachIndexed { index, text ->
            if (index > 0) append(separator(index))
            append(text.trim())
        }
    }

    /**
     * 번역된 텍스트를 구분자로 잘라 블록별 번역문으로 되돌립니다.
     *
     * @return 블록 수만큼의 번역문. 구분자가 사라졌거나 번호가 어긋나면 `null`(→ 개별 번역 폴백).
     */
    fun splitBatch(translated: String, count: Int): List<String>? {
        if (count <= 0) return emptyList()
        if (count == 1) return listOf(translated.trim())

        val matches = MARKER.findAll(translated).toList()
        if (matches.size != count - 1) return null

        val slots = HashMap<Int, String>(count)
        slots[0] = translated.substring(0, matches.first().range.first)
        matches.forEachIndexed { order, match ->
            val index = match.groupValues[1].toHalfWidthInt() ?: return null
            // 같은 번호가 두 번 나오면 잘라 낼 수 없습니다.
            if (slots.containsKey(index)) return null
            val end = if (order + 1 < matches.size) matches[order + 1].range.first else translated.length
            slots[index] = translated.substring(match.range.last + 1, end)
        }
        if (slots.keys != (0 until count).toSet()) return null

        // 번역기가 블록 사이에 넣은 줄바꿈은 경계 표시일 뿐이므로 걷어냅니다.
        return (0 until count).map { slots.getValue(it).trim() }
    }

    /**
     * 블록 목록을 요청 단위로 나눕니다.
     *
     * @param maxBlocks 한 묶음의 블록 수 상한
     * @param maxChars 한 묶음의 글자 수 상한(빈 블록은 글자 수로 세지 않습니다)
     * @return 각 묶음에 들어갈 **원본 인덱스** 목록(원래 순서 유지)
     */
    fun planChunks(
        texts: List<String>,
        maxBlocks: Int = DEFAULT_MAX_BLOCKS,
        maxChars: Int = DEFAULT_MAX_CHARS
    ): List<List<Int>> {
        if (texts.isEmpty()) return emptyList()
        val blockLimit = maxBlocks.coerceAtLeast(1)
        val charLimit = maxChars.coerceAtLeast(1)

        val chunks = ArrayList<List<Int>>()
        var current = ArrayList<Int>()
        var currentChars = 0

        texts.forEachIndexed { index, text ->
            val chars = text.trim().length
            val wouldOverflow = current.isNotEmpty() &&
                (current.size + 1 > blockLimit || currentChars + chars > charLimit)
            if (wouldOverflow) {
                chunks.add(current)
                current = ArrayList(blockLimit)
                currentChars = 0
            }
            current.add(index)
            currentChars += chars
        }
        if (current.isNotEmpty()) chunks.add(current)
        return chunks
    }

    /** 전각 숫자(１２３)를 반각으로 바꿔 읽습니다. 구분자에서 숫자만 전각으로 바뀌는 경우가 있습니다. */
    private fun String.toHalfWidthInt(): Int? {
        val normalized = map { char ->
            if (char in '０'..'９') ('0' + (char - '０')) else char
        }.joinToString("")
        return normalized.toIntOrNull()
    }
}
