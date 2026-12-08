package com.hippo.ehviewer.download.source

import com.ehviewer.core.download.ManifestPage
import okio.Path.Companion.toPath
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 清单记录的字节数与实际文件大小是否对得上。
 *
 * 起因（2026-12-08 异常路径审计）：截断到 800 字节的 jpg 会被 `BitmapFactory`
 * 宽容地解成一张 1080×1920 灰图，状态变 Ready、日志无失败，界面上是一片白。
 * 尺寸校验拦不住这一档，只能靠「落盘时把真实字节数记进清单，读的时候比对」。
 */
class PageSizeAcceptableTest {
    @Test
    fun exactMatchPasses() {
        assertTrue(pageSizeAcceptable(45355, 45355))
    }

    @Test
    fun missingRecordSkipsCheck() {
        // 老清单没有 bytes：行为必须和以前一样
        assertTrue(pageSizeAcceptable(null, 45355))
        assertTrue(pageSizeAcceptable(0, 45355))
    }

    @Test
    fun truncatedFileIsRejected() {
        // 45355 → 800 字节，典型截断
        assertFalse(pageSizeAcceptable(45355, 800))
        assertFalse(pageSizeAcceptable(45355, 0))
        assertFalse(pageSizeAcceptable(45355, null))
    }

    @Test
    fun slightlySmallerStillAccepted() {
        // 90%~100% 之间放过：宁可偶尔多读一张，也别把正常文件误判成坏
        assertTrue(pageSizeAcceptable(1000, 900))
        assertTrue(pageSizeAcceptable(1000, 999))
        assertFalse(pageSizeAcceptable(1000, 899))
    }

    @Test
    fun largerThanRecordIsRejected() {
        // 比记录大说明文件被换过/追加过，不是下载时那份
        assertFalse(pageSizeAcceptable(1000, 1200))
    }

    @Test
    fun manifestBytesRoundTrip() {
        // 序列化能带上 bytes，老文件没有这个键时读出来是 null
        val withBytes = ManifestPage(url = "https://x/1.jpg", bytes = 45355)
        val without = ManifestPage(url = "https://x/2.jpg")
        assertTrue(withBytes.bytes == 45355L)
        assertTrue(without.bytes == null)
    }
}
