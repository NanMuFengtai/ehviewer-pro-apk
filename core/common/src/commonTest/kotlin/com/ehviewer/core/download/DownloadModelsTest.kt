package com.ehviewer.core.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadModelsTest {
    @Test
    fun `扩展名规范化`() {
        assertEquals("webp", normalizeExtension("webp"))
        assertEquals("webp", normalizeExtension("image/webp"))
        assertEquals("webp", normalizeExtension(".WEBP"))
        assertEquals("jpg", normalizeExtension("jpeg"))
        assertEquals("png", normalizeExtension(" image/png "))
        assertNull(normalizeExtension(null))
        assertNull(normalizeExtension(""))
        assertNull(normalizeExtension("a"))
        assertNull(normalizeExtension("web-p"))
        assertNull(normalizeExtension("toolong"))
    }

    @Test
    fun `从 URL 推扩展名`() {
        assertEquals("webp", extensionFromUrl("https://img.example/data/4100/84/001.webp?verify=1796515200-abc"))
        assertEquals("jpg", extensionFromUrl("https://img.example/a/001.JPG"))
        assertNull(extensionFromUrl("https://img.example/a/001"))
        assertNull(extensionFromUrl("https://img.example/a/001?sig=.jpg"))
    }

    @Test
    fun `DownloadPage 扩展名优先级`() {
        // 显式给的赢
        assertEquals("png", DownloadPage(url = "https://x/001.webp", ext = "png").extension())
        // 没给就用 URL
        assertEquals("webp", DownloadPage(url = "https://x/001.webp").extension())
        // 都没有就兜底
        assertEquals(DEFAULT_DOWNLOAD_EXT, DownloadPage(url = "https://x/001").extension())
        // 显式给的值不合法时继续往下退，不会写出奇怪的文件名
        assertEquals("webp", DownloadPage(url = "https://x/001.webp", ext = "??? ").extension())
    }

    @Test
    fun `断点计划跳过已下载`() {
        assertEquals(listOf(0, 2), pendingPages(3, setOf(1)))
        assertEquals(emptyList<Int>(), pendingPages(3, setOf(0, 1, 2)))
        assertEquals(listOf(0, 1), pendingPages(2, emptySet()))
        assertTrue(pendingPages(0, emptySet()).isEmpty())
        // 越界的已有页号（页数变少）不影响计划：只有真实存在的页号能跳过
        assertEquals(listOf(1), pendingPages(2, setOf(0, 5, 99)))
    }

    @Test
    fun `从目录还原已下载的页`() {
        val names = listOf(
            "00000001.webp",
            "00000002.tmp",
            "00000003.jpg",
            "ComicInfo.xml",
            "123.cbz",
            "00000012.png",
            "0000abcd.png",
        )
        val sizes = mapOf("00000001.webp" to 100L, "00000003.jpg" to 300L)
        val result = existingPages(names, sizes, total = 5)
        // 1、3 是有效页；2 是 tmp；12 越界；xml/cbz/非数字名都不算
        assertEquals(setOf(0, 2), result.keys)
        assertEquals(100L, result[0])
        assertEquals(300L, result[2])
    }
}
