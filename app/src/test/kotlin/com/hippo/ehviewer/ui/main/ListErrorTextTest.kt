package com.hippo.ehviewer.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 列表错误文案。
 *
 * 断网时界面原来显示的是一整段 Cronet 异常，用户既看不懂也不知道能重试。
 */
class ListErrorTextTest {
    @Test
    fun disconnectedCronetMessageBecomesHuman() {
        val raw = "Exception in CronetUrlRequest: net::ERR_INTERNET_DISCONNECTED, " +
            "ErrorCode=2, InternalErrorCode=-106, Retryable=false"
        assertEquals("网络不可用，请检查连接后重试", friendlyErrorText(raw))
    }

    @Test
    fun unknownHostIsTreatedAsOffline() {
        assertEquals("网络不可用，请检查连接后重试", friendlyErrorText("java.net.UnknownHostException: e-hentai.org"))
    }

    @Test
    fun timeoutHasItsOwnText() {
        assertTrue(friendlyErrorText("java.net.SocketTimeoutException: timeout").contains("超时"))
    }

    @Test
    fun authAndServerErrorsHaveShortTexts() {
        assertTrue(friendlyErrorText("HTTP 401 Unauthorized").contains("登录"))
        assertTrue(friendlyErrorText("HTTP 503 Service Unavailable").contains("服务器"))
    }

    @Test
    fun emptyErrorStillSaysSomething() {
        assertEquals("加载失败，请稍后重试", friendlyErrorText(null))
        assertEquals("加载失败，请稍后重试", friendlyErrorText("   "))
    }

    @Test
    fun unknownErrorKeepsShortPrefixAndTruncates() {
        val long = "x".repeat(200)
        val text = friendlyErrorText(long)
        assertTrue(text.startsWith("加载失败："))
        assertTrue("截断后不该超过 90 字，实际 ${text.length}", text.length <= 90)
    }

    @Test
    fun connectionClosedReadsAsInterrupted() {
        val raw = "Exception in CronetUrlRequest: net::ERR_CONNECTION_CLOSED, ErrorCode=5, InternalErrorCode=-100, Retryable=true"
        assertEquals("连接被中断，换个网络或稍后重试", friendlyErrorText(raw))
    }

    @Test
    fun certificateErrorReadsAsInterception() {
        assertEquals("安全连接失败，可能是代理或网络拦截", friendlyErrorText("javax.net.ssl.SSLHandshakeException: PKIX path building failed"))
    }
}
