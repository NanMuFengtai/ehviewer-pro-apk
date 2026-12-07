package com.ehviewer.core.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ErrorTextTest {

    private val nsError =
        "Exception in http request: Error Domain=NSURLErrorDomain Code=-1003 " +
            "\"未能找到使用指定主机名的服务器。\" UserInfo={_kCFStreamErrorCodeKey=8, " +
            "NSLocalizedDescription=未能找到使用指定主机名的服务器。, " +
            "NSErrorFailingURLStringKey=https://invalid.invalid/probe-0.webp}"

    @Test
    fun appleLocalizedDescriptionIsPickedOut() {
        val text = ErrorText.short(nsError)
        assertEquals("未能找到使用指定主机名的服务器。", text)
    }

    @Test
    fun longPlainMessageIsTruncated() {
        val text = ErrorText.short("x".repeat(200))
        assertTrue(text.length <= ErrorText.MAX_LENGTH)
        assertTrue(text.endsWith("…"))
    }

    @Test
    fun onlyFirstLineIsKept() {
        assertEquals("连接超时", ErrorText.short("连接超时\n第二行\n第三行"))
    }

    @Test
    fun emptyFallsBack() {
        assertEquals("未知错误", ErrorText.short(null))
        assertEquals("未知错误", ErrorText.short("   "))
        assertEquals("换个说法", ErrorText.short("", fallback = "换个说法"))
    }

    @Test
    fun whitespaceIsCollapsed() {
        assertEquals("第 2 页 解码失败", ErrorText.short("第 2 页   解码失败"))
    }
}
