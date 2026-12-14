package com.hsm.floatingtranslator.util

/**
 * 실패 원인을 **사용자가 읽고 판단할 수 있는 한 줄**로 만듭니다 (v3.0.3).
 *
 * 제보: "언어 모델 다운로드도 안 되는데" — 모델 다운로드가 실패해도 화면에는
 * "모델을 내려받지 못했어요"만 떠서, Google Play 서비스 문제인지 네트워크(VPN·DNS) 문제인지
 * 알 수 없었습니다. 이제 예외 클래스 이름·ML Kit 코드·메시지를 그대로 보여 주고,
 * 알아볼 수 있는 경우에는 짧은 안내를 덧붙입니다.
 *
 * 기기 화면에 보이는 문구라서 비밀 값은 담지 않습니다(예외 메시지만).
 * Android API를 쓰지 않아 JVM 단위 테스트로 확인합니다.
 */
object FailureReason {

    /** 메시지 한 조각의 최대 길이. 화면이 길어지지 않게 자릅니다. */
    const val MAX_MESSAGE_CHARS = 140

    /** 안내까지 붙인 전체 최대 길이. */
    const val MAX_SUMMARY_CHARS = 220

    /**
     * @param error 실패 원인(없으면 "알 수 없는 오류")
     * @param mlKitCode ML Kit 예외의 `errorCode` (있으면 클래스 이름 옆에 표시)
     */
    fun describe(error: Throwable?, mlKitCode: Int? = null): String {
        val type = error?.javaClass?.simpleName?.takeIf { it.isNotBlank() } ?: UNKNOWN_TYPE
        val header = if (mlKitCode != null) "$type (code $mlKitCode)" else type
        val message = error?.message?.let { compact(it) }.orEmpty()
        val detail = if (message.isEmpty()) header else "$header: $message"
        val hint = hintFor(detail, mlKitCode)
        val summary = if (hint == null) detail else "$detail · $hint"
        return summary.take(MAX_SUMMARY_CHARS)
    }

    /** 여러 줄 메시지를 한 줄로 줄이고 길이를 자릅니다. */
    fun compact(raw: String): String {
        val oneLine = raw
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (oneLine.length <= MAX_MESSAGE_CHARS) {
            oneLine
        } else {
            oneLine.take(MAX_MESSAGE_CHARS - 1) + "…"
        }
    }

    /**
     * 알려진 원인이면 짧은 안내를, 모르면 null을 돌려줍니다.
     * ML Kit 코드(Google Play 서비스 공통 상태 코드)를 먼저 보고, 없으면 메시지의 낱말로 판단합니다.
     */
    fun hintFor(detail: String, mlKitCode: Int? = null): String? {
        codeHint(mlKitCode)?.let { return it }
        val text = detail.lowercase()
        return when {
            text.containsAny("unable to resolve host", "unknownhost", "nodename nor servname", "econnrefused", "no address associated") ->
                "네트워크·DNS 확인"
            text.containsAny("timeout", "timed out", "시간 초과") ->
                "응답 없이 시간 초과"
            text.containsAny("play services", "googleplayservices", "service_missing", "api_not_available", "gms") ->
                "Google Play 서비스 확인"
            text.containsAny("ssl", "certificate", "trust anchor", "certpath") ->
                "보안 연결(SSL) 문제"
            text.containsAny("no space", "disk", "enospc", "저장 공간") ->
                "기기 저장 공간 부족"
            text.containsAny("permission", "denied", "eperm") ->
                "권한 문제"
            else -> null
        }
    }

    /** Google Play 서비스 / ML Kit 공통 상태 코드별 안내. */
    private fun codeHint(code: Int?): String? = when (code) {
        1 -> "Google Play 서비스가 없음"
        2 -> "Google Play 서비스 업데이트 필요"
        3 -> "Google Play 서비스가 사용 중지됨"
        7 -> "네트워크 오류(연결 확인)"
        9 -> "Google Play 서비스가 잘못된 상태"
        10 -> "개발자 설정 오류"
        13 -> "Google Play 서비스 내부 오류"
        15 -> "응답 없이 시간 초과"
        17 -> "Google Play 서비스에 연결되지 않음"
        else -> null
    }

    private fun String.containsAny(vararg needles: String): Boolean =
        needles.any { contains(it) }

    private const val UNKNOWN_TYPE = "알 수 없는 오류"
}
