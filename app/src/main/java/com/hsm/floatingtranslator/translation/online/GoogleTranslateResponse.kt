package com.hsm.floatingtranslator.translation.online

import org.json.JSONArray
import org.json.JSONObject

/**
 * 구글 번역 응답(`translate_a/single`)에서 번역문만 뽑아냅니다 (v3.1.0).
 *
 * 응답은 두 모양 중 하나입니다.
 * - 기본(`dt=t`): `[[["번역","원문",null,null,10],["...",...]],null,"en",...]`
 *   → 바깥 배열의 0번이 **문장 조각 배열**이고, 각 조각의 0번이 번역문입니다.
 * - `dj=1` 을 붙였을 때: `{"sentences":[{"trans":"번역","orig":"원문"},...],...}`
 *   → `sentences[].trans` 를 이어 붙입니다.
 *
 * 번역기는 긴 글을 문장 단위로 나눠 돌려주므로, 조각을 **원래 순서대로 이어 붙여야** 전체
 * 번역문이 됩니다. 형식이 깨졌으면 `null` 을 돌려 호출자가 실패로 처리합니다.
 */
object GoogleTranslateResponse {

    /** 응답 본문에서 번역문을 뽑습니다. 뽑을 수 없으면 null. */
    fun parse(body: String?): String? {
        val text = body?.trim().orEmpty()
        if (text.isEmpty()) return null
        return when (text.first()) {
            '[' -> parseSegments(text)
            '{' -> parseSentences(text)
            else -> null
        }
    }

    /** `[[["번역","원문",...],...], ...]` 형식. */
    private fun parseSegments(text: String): String? = runCatching {
        val root = JSONArray(text)
        val segments = root.optJSONArray(0) ?: return null
        val builder = StringBuilder()
        for (index in 0 until segments.length()) {
            val segment = segments.optJSONArray(index) ?: continue
            builder.append(segment.optString(0, ""))
        }
        builder.toString().takeIf { it.isNotBlank() }
    }.getOrNull()

    /** `{"sentences":[{"trans":"번역",...},...]}` 형식. */
    private fun parseSentences(text: String): String? = runCatching {
        val root = JSONObject(text)
        val sentences = root.optJSONArray("sentences") ?: return null
        val builder = StringBuilder()
        for (index in 0 until sentences.length()) {
            val sentence = sentences.optJSONObject(index) ?: continue
            builder.append(sentence.optString("trans", ""))
        }
        builder.toString().takeIf { it.isNotBlank() }
    }.getOrNull()
}
