package com.hsm.floatingtranslator.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

/**
 * 모델 다운로드가 실패했을 때 **화면에 실제 원인**이 보이도록 만드는 문구 규칙.
 * "모델 다운로드도 안 되는데" 제보 뒤, Google Play 서비스 문제인지 네트워크 문제인지
 * 사용자가 바로 알아볼 수 있는지 확인합니다.
 */
class FailureReasonTest {

    @Test
    fun unknownFailureStillSaysSomething() {
        assertEquals("알 수 없는 오류", FailureReason.describe(error = null))
        assertEquals("알 수 없는 오류", FailureReason.describe(error = null, mlKitCode = null))
    }

    @Test
    fun exceptionClassNameAndMessageAreShown() {
        val text = FailureReason.describe(IllegalStateException("boom"))
        assertEquals("IllegalStateException: boom", text)
    }

    @Test
    fun mlKitCodeIsShownNextToTheClassName() {
        val text = FailureReason.describe(RuntimeException("download failed"), mlKitCode = 13)
        assertTrue(text, text.startsWith("RuntimeException (code 13): download failed"))
        assertTrue(text, text.contains("Google Play 서비스 내부 오류"))
    }

    @Test
    fun networkCodeAndNetworkMessagesGiveNetworkHint() {
        assertEquals(
            "RuntimeException (code 7): x · 네트워크 오류(연결 확인)",
            FailureReason.describe(RuntimeException("x"), mlKitCode = 7)
        )
        val dns = FailureReason.describe(UnknownHostException("Unable to resolve host \"dl.google.com\""))
        assertTrue(dns, dns.contains("UnknownHostException"))
        assertTrue(dns, dns.contains("네트워크·DNS 확인"))
    }

    @Test
    fun commonCauseCodesGetTheirOwnHint() {
        assertTrue(FailureReason.describe(RuntimeException("x"), mlKitCode = 1).contains("없음"))
        assertTrue(FailureReason.describe(RuntimeException("x"), mlKitCode = 2).contains("업데이트 필요"))
        assertTrue(FailureReason.describe(RuntimeException("x"), mlKitCode = 3).contains("사용 중지"))
        assertTrue(FailureReason.describe(RuntimeException("x"), mlKitCode = 15).contains("시간 초과"))
        assertTrue(FailureReason.describe(RuntimeException("x"), mlKitCode = 17).contains("연결되지 않음"))
    }

    @Test
    fun timeoutMessagesAreRecognised() {
        val text = FailureReason.describe(IOException("Connection timed out"))
        assertTrue(text, text.contains("응답 없이 시간 초과"))
    }

    @Test
    fun unknownCodeAndMessageGetNoHint() {
        assertNull(FailureReason.hintFor("Something odd happened", mlKitCode = 4242))
        // 안내는 못 붙여도 코드와 메시지는 그대로 보여 줍니다(사용자가 검색해 볼 수 있게).
        assertEquals(
            "RuntimeException (code 4242): Something odd happened",
            FailureReason.describe(RuntimeException("Something odd happened"), mlKitCode = 4242)
        )
    }

    @Test
    fun multiLineMessagesAreFoldedToOneLine() {
        val text = FailureReason.describe(IOException("line one\nline two\r\n\nline three"))
        assertFalse(text.contains("\n"))
        assertEquals("IOException: line one line two line three", text)
    }

    @Test
    fun longMessagesAreTrimmedButKeepTheClassName() {
        val long = "가".repeat(500)
        val text = FailureReason.describe(IOException(long))
        assertTrue(text.length <= FailureReason.MAX_SUMMARY_CHARS)
        assertTrue(text, text.startsWith("IOException: "))
        assertTrue(text, text.endsWith("…"))
    }
    @Test
    fun blankMessageFallsBackToTheClassName() {
        assertEquals("IOException", FailureReason.describe(IOException("   ")))
        assertEquals("IOException", FailureReason.describe(IOException("")))
    }

    @Test
    fun compactKeepsShortMessagesUntouched() {
        assertEquals("짧은 메시지", FailureReason.compact("  짧은   메시지 "))
    }
}
