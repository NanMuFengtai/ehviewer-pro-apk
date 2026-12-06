package com.hippo.ehviewer.picacg

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import com.ehviewer.core.source.SourceSession
import com.ehviewer.core.source.picacg.PicacgSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * picacg 下载计划层（[PicacgDownloader]）的行为。
 *
 * 全部跑在内测假数据上（[PicacgFake]），不联网、不需要账号：
 * 假数据正好是「一本 48 页 · 2 话」，每话 12 页，页地址是 `fake-image:p<话>-<页>`，
 * 所以「章节间有没有串」可以直接从 URL 前缀看出来。
 */
class PicacgDownloaderTest {

    /** 列表第 1 页第 1 本：假数据的 id 现在也是合法的 24 位十六进制（PicacgId 能过）。 */
    private val galleryId = PicacgFake.idOf(100)

    @Test
    fun planWalksChaptersInOrder() = runBlocking {
        val http = FakeHttp()
        val plan = PicacgDownloader { source(http) }.plan(galleryId)

        assertEquals(galleryId, plan.galleryId)
        // 编号 100 的种子 → 100 % 6 = 4，对到「図書館の静寂」那张卡
        assertEquals("测试本·図書館の静寂", plan.title)
        assertEquals(listOf(1, 2), plan.chapters.map { it.order })
        assertEquals(listOf("1", "2"), plan.chapters.map { it.id })
        assertEquals(listOf("第 1 话 前編", "第 2 话 後編"), plan.chapters.map { it.title })
        assertEquals(listOf("01-第 1 话 前編", "02-第 2 话 後編"), plan.chapters.map { it.dirName })
        assertTrue(plan.skipped.isEmpty())
        assertEquals(24, plan.pageCount)

        // 第 1 话的页来自不带 chapter 的那次 detail，第 2 话是单独取的；
        // 章节必须按顺序拉，不能并行乱序（否则 401 时错误文案会指向错的话）
        val firstPages = http.paths.indexOfFirst { it.contains("/order/1/pages") }
        val secondPages = http.paths.indexOfFirst { it.contains("/order/2/pages") }
        assertTrue("第 2 话必须排在第 1 话之后取", secondPages > firstPages)
        assertEquals("第 1 话只取一次（复用 detail 带回的页）", 1, http.paths.count { it.contains("/order/1/pages") })
        // includeRelated = false：下载取页不该顺带拉相关推荐（一本 12 话就是 12 次白请求）
        assertTrue("下载时不该请求 recommendation：${http.paths}", http.paths.none { it.contains("recommendation") })
    }

    @Test
    fun chaptersDoNotMixPages() = runBlocking {
        val plan = PicacgDownloader { source(FakeHttp()) }.plan(galleryId)

        val chapter1 = plan.chapterOf(1) ?: error("计划里没有第 1 话")
        val chapter2 = plan.chapterOf(2) ?: error("计划里没有第 2 话")
        assertEquals(12, chapter1.pages.size)
        assertEquals(12, chapter2.pages.size)
        assertTrue("第 1 话混进了别话的页", chapter1.pages.all { it.primaryUrl.contains("/static/p1-") })
        assertTrue("第 2 话混进了别话的页", chapter2.pages.all { it.primaryUrl.contains("/static/p2-") })
        // 两话的页地址不能有交集
        val overlap = chapter1.pages.map { it.primaryUrl }.intersect(chapter2.pages.map { it.primaryUrl }.toSet())
        assertTrue("两话有重复页：$overlap", overlap.isEmpty())
    }

    @Test
    fun failedChapterIsSkipped() = runBlocking {
        // 只让第 2 话的页表 500，第 1 话正常
        val http = FakeHttp(fail = { path -> if (path.contains("/order/2/pages")) "boom" else null })
        val plan = PicacgDownloader { source(http) }.plan(galleryId)

        assertEquals(listOf(1), plan.chapters.map { it.order })
        assertEquals(12, plan.pageCount)
        assertEquals(1, plan.skipped.size)
        val skipped = plan.skipped.single()
        assertEquals(2, skipped.order)
        assertEquals("第 2 话 後編", skipped.title)
        // 原因要能读，不能是空字符串或者栈
        assertTrue(skipped.reason, skipped.reason.contains("500"))
    }

    @Test
    fun allChaptersFailedThrows() = runBlocking {
        val http = FakeHttp(fail = { path -> if (path.contains("/pages?")) "boom" else null })
        try {
            PicacgDownloader { source(http) }.plan(galleryId)
            fail("一页都没取到应该抛异常，而不是返回空计划")
        } catch (e: SourceException) {
            assertTrue(e.message.orEmpty().isNotBlank())
        }
    }

    @Test
    fun signedOutFailsWithLoginHint() = runBlocking {
        try {
            PicacgDownloader { source(FakeHttp(), signedIn = false) }.plan(galleryId)
            fail("没登录就该失败")
        } catch (e: SourceException.Unauthorized) {
            assertTrue(e.message.orEmpty().contains("登录"))
        }
    }

    @Test
    fun chapterDirNameIsSortableAndSafe() {
        // 两位补零：字符串排序 == 阅读顺序
        assertEquals("02-x", picacgChapterDirName(2, "x"))
        assertEquals("10-x", picacgChapterDirName(10, "x"))
        assertTrue(picacgChapterDirName(2, "x") < picacgChapterDirName(10, "x"))

        // 非法字符换掉，不能出现路径分隔符
        val dirty = picacgChapterDirName(1, """a/b\c:d*e?f"g<h>i|j""")
        assertEquals("01-a_b_c_d_e_f_g_h_i_j", dirty)
        assertFalse(dirty.contains('/'))
        assertFalse(dirty.contains('\\'))

        // 空白折叠 + 空标题兜底
        assertEquals("03-a b", picacgChapterDirName(3, "  a \t  b  "))
        assertEquals("04-未命名", picacgChapterDirName(4, "   "))

        // 超长标题截断（中文按字符算）
        val long = picacgChapterDirName(5, "长".repeat(200))
        assertTrue(long.length <= 3 + 60)
        assertTrue(long.endsWith("长"))
    }

    // ---------------------------------------------------------------- 假传输层

    private fun source(http: SourceHttp, signedIn: Boolean = true): PicacgSource = PicacgSource(
        http = http,
        session = if (signedIn) SIGNED_IN else SIGNED_OUT,
    )

    private class FakeHttp(
        private val fail: (String) -> String? = { null },
    ) : SourceHttp {

        val paths = mutableListOf<String>()

        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            range: LongRange?,
        ): SourceResponse = respond(url)

        override suspend fun post(
            url: String,
            headers: Map<String, String>,
            body: ByteArray,
        ): SourceResponse = respond(url)

        private fun respond(url: String): SourceResponse {
            val path = url.substringAfter("picaapi.picacomic.com/", url)
            paths += path
            fail(path)?.let { throw SourceException.Http(status = 500, url = url, message = it) }
            return PicacgFake.response(path)
        }
    }

    private companion object {
        val SIGNED_IN = object : SourceSession {
            override val signedIn: Boolean = true
            override suspend fun authHeaders(): Map<String, String> = mapOf("authorization" to PicacgFake.TOKEN)
        }
        val SIGNED_OUT = object : SourceSession {
            override val signedIn: Boolean = false
            override suspend fun authHeaders(): Map<String, String> = emptyMap()
        }
    }
}
