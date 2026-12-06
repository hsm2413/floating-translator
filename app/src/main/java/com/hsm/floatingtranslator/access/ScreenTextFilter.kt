package com.hsm.floatingtranslator.access

/**
 * 화면에서 읽은 문자열을 번역에 보내기 전에 다듬는 순수 규칙 모음.
 *
 * 안드로이드 API를 전혀 쓰지 않으므로 JVM에서 그대로 시험할 수 있습니다.
 *
 * - [isUrlBarId] 브라우저 주소창·검색창 노드인지 (viewIdResourceName 기준)
 * - [looksLikeUrl] 주소·쿼리 파라미터 덩어리인지
 * - [cleanLine] 기호만 있는 토큰과 바로 붙은 중복 토큰을 정리
 * - [cleanText] 위 규칙을 여러 줄 텍스트(스크린샷 OCR 결과 등)에 적용
 * - [isTranslatable] 번역할 필요가 없는 블록(숫자·기호만, 이미 한국어) 판별
 * - [similarity] 두 화면이 같은 화면인지 판단할 때 쓰는 단어 겹침 비율
 */
object ScreenTextFilter {

    /** 이보다 짧은 토큰/줄은 UI 잡음으로 봅니다. */
    const val MIN_LINE_LENGTH = 2

    /** 글자 중 한글 비율이 이 값을 넘으면 이미 한국어인 블록으로 보고 번역에서 뺍니다. */
    const val KOREAN_DOMINANT_RATIO = 0.4f

    /** 이보다 글자가 적은 블록은 번역하지 않습니다(숫자·기호·한 글자 버튼 등). */
    private const val MIN_TRANSLATABLE_LETTERS = 2

    /** `?a=` · `&b=` 같은 쿼리 표시가 이만큼 붙으면 주소 문자열로 봅니다. */
    private const val URL_QUERY_MARKER_MIN = 2

    /** 주소창·검색창 노드의 viewIdResourceName에 들어가는 조각들. */
    private val URL_BAR_HINTS = listOf(
        "url_bar",
        "urlbar",
        "omnibox",
        "location_bar",
        "address_bar",
        "search_box"
    )

    private val SCHEME_RE = Regex("""(?i)\b(?:https?|ftp)://""")

    /**
     * `aje.com/kor?utm_term=…` 처럼 도메인(+경로) 형태.
     * TLD 목록은 자주 보이는 것만 두고, 뒤에 붙은 경로까지 한 덩어리로 잡습니다.
     */
    private val DOMAIN_RE = Regex(
        "(?i)\\b[a-z0-9][a-z0-9-]{0,62}\\." +
            "(?:com|net|org|edu|gov|mil|co\\.kr|or\\.kr|ne\\.kr|go\\.kr|ac\\.kr|re\\.kr|pe\\.kr|" +
            "io|ai|app|dev|tv|me|info|biz|shop|store|news|blog|xyz|link|site|" +
            "kr|jp|cn|us|uk|de|fr|es|it|ru|br|in|vn|id|tr|nl|pl|ca|au|tw|hk|sg|th|ph|my)" +
            "(?:/\\S*)?"
    )

    /** 광고·추적 쿼리 파라미터 이름. 하나만 보여도 주소일 가능성이 매우 높습니다. */
    private val TRACKING_PARAM_RE = Regex(
        "(?i)\\b(?:utm_[a-z]+|gclid|gbraid|wbraid|fbclid|msclkid|yclid|" +
            "hsa_[a-z]+|gad_source|gad_campaignid|srsltid|_gl|mc_[a-z]+|ref_src)="
    )

    private val QUERY_MARKER_RE = Regex("""[?&][a-z0-9_]{1,32}=""")

    private val WHITESPACE_RE = Regex("\\s+")
    private val CONTROL_CHARS_RE = Regex("[\\u0000-\\u001F\\u007F]+")
    private val WORD_SPLIT_RE = Regex("[^\\p{L}\\p{N}]+")

    /** 브라우저 주소창·검색창처럼 주소가 들어 있는 노드인지. */
    fun isUrlBarId(viewIdResourceName: String?): Boolean {
        val id = viewIdResourceName?.lowercase() ?: return false
        return URL_BAR_HINTS.any { id.contains(it) }
    }

    /** 주소·쿼리 파라미터 덩어리라서 번역할 필요가 없는 줄인지. */
    fun looksLikeUrl(line: String): Boolean {
        val compact = line.trim()
        if (compact.length < 4) return false
        // http:// https:// ftp:// — 주소가 들어 있으면 줄 전체를 번역하지 않습니다.
        if (SCHEME_RE.containsMatchIn(compact)) return true
        // utm_term=… · gclid=… 같은 추적 파라미터.
        if (TRACKING_PARAM_RE.containsMatchIn(compact)) return true
        // a=1&b=2&c=3 처럼 쿼리 표시가 여러 개 붙은 덩어리.
        val queryMarkers = QUERY_MARKER_RE.findAll(compact).count()
        if (queryMarkers >= URL_QUERY_MARKER_MIN) return true
        // 인코딩된 주소 조각(%20 등) + 앰퍼샌드가 섞인 경우.
        if (compact.contains("%20") && compact.count { it == '&' } >= 1) return true

        val domain = DOMAIN_RE.find(compact) ?: return false
        // 공백 없이 도메인 덩어리 하나로 끝나는 짧은 문자열(주소창 텍스트).
        if (!compact.contains(' ') && compact.length <= 48) return true
        // 긴 문장 속에 섞인 경우: 경로(/)가 붙은 도메인이 줄의 상당 부분을 차지할 때만 주소로 봅니다.
        val share = domain.value.length.toFloat() / compact.length
        return domain.value.contains('/') && share >= 0.4f
    }

    /**
     * 한 줄을 정리합니다.
     * - 제어 문자/중복 공백 정리
     * - 글자·숫자가 하나도 없는 토큰(기호만 있는 `|`, `→`, `•` 등) 제거
     * - 바로 이어서 반복되는 같은 토큰(`꺼짐 꺼짐 꺼짐`) 제거
     */
    fun cleanLine(line: String): String {
        val collapsed = CONTROL_CHARS_RE.replace(line, " ")
            .replace(WHITESPACE_RE, " ")
            .trim()
        if (collapsed.isEmpty()) return ""

        val tokens = collapsed.split(' ')
        val kept = ArrayList<String>(tokens.size)
        for (token in tokens) {
            if (token.isEmpty()) continue
            if (token.none { it.isLetterOrDigit() }) continue
            val previous = kept.lastOrNull()
            if (previous != null &&
                previous.equals(token, ignoreCase = true) &&
                token.length <= 12
            ) {
                continue
            }
            kept.add(token)
        }
        return kept.joinToString(" ")
    }

    /** 스크린샷 OCR처럼 통째로 들어온 텍스트에 [cleanLine] + [looksLikeUrl]를 줄 단위로 적용합니다. */
    fun cleanText(text: String): String = text.lineSequence()
        .map { cleanLine(it) }
        .filter { it.length >= MIN_LINE_LENGTH && !looksLikeUrl(it) }
        .joinToString("\n")

    /**
     * 이 블록을 번역해 화면에 덮어야 하는지 판단합니다.
     *
     * - 글자(letter)가 거의 없는 블록(순수 숫자·기호·타임스탬프) → 번역하지 않음
     * - 글자의 상당 부분이 이미 한글인 블록 → 원래 한국어 UI 이므로 그대로 둠
     *   (영어·일본어·중국어 등 외국어 글자만 있는 블록은 한글 비율 0 이라 모두 통과)
     */
    fun isTranslatable(text: String): Boolean {
        var letters = 0
        var hangul = 0
        for (ch in text) {
            if (!ch.isLetter()) continue
            letters++
            if (isHangul(ch)) hangul++
        }
        if (letters < MIN_TRANSLATABLE_LETTERS) return false
        return hangul.toFloat() / letters < KOREAN_DOMINANT_RATIO
    }

    /** 완성형 한글 음절과 호환 자모(ㄱ~ㅎ, ㅏ~ㅣ)를 모두 한글로 봅니다. */
    fun isHangul(ch: Char): Boolean {
        val code = ch.code
        return code in 0xAC00..0xD7A3 || code in 0x1100..0x11FF || code in 0x3130..0x318F
    }

    /**
     * 두 텍스트가 얼마나 비슷한지(0..1). 단어 집합의 Jaccard 비율입니다.
     * 사용자가 결과 카드를 닫은 뒤 "같은 화면"인지 판단하는 데 씁니다.
     */
    fun similarity(a: String, b: String): Float {
        if (a == b) return 1f
        val wordsA = words(a)
        val wordsB = words(b)
        if (wordsA.isEmpty() || wordsB.isEmpty()) return 0f
        var shared = 0
        for (word in wordsA) if (wordsB.contains(word)) shared++
        val union = wordsA.size + wordsB.size - shared
        return if (union <= 0) 0f else shared.toFloat() / union
    }

    private fun words(text: String): Set<String> =
        text.lowercase().split(WORD_SPLIT_RE).filter { it.length >= 2 }.toSet()
}
