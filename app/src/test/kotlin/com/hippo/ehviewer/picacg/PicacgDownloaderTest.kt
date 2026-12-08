package com.hippo.ehviewer.picacg

import com.ehviewer.core.download.extension
import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import com.ehviewer.core.source.SourceSession
import com.ehviewer.core.source.picacg.PicacgFake
import com.ehviewer.core.source.picacg.PicacgId
import com.ehviewer.core.source.picacg.PicacgSource
import com.hippo.ehviewer.download.source.DownloadHttpException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        val plan = PicacgDownloader { source(http) }.loadPlan(galleryId)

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
        val plan = PicacgDownloader { source(FakeHttp()) }.loadPlan(galleryId)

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
        val plan = PicacgDownloader { source(http) }.loadPlan(galleryId)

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
            PicacgDownloader { source(http) }.loadPlan(galleryId)
            fail("一页都没取到应该抛异常，而不是返回空计划")
        } catch (e: SourceException) {
            assertTrue(e.message.orEmpty().isNotBlank())
        }
    }

    @Test
    fun signedOutFailsWithLoginHint() = runBlocking {
        try {
            PicacgDownloader { source(FakeHttp(), signedIn = false) }.loadPlan(galleryId)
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

    @Test
    fun planMapsToDownloadPlanWithChapterDirs() = runBlocking {
        val plan = PicacgDownloader { source(FakeHttp()) }.plan(galleryId, null)

        assertEquals(2, plan.chapters.size)
        assertEquals(24, plan.totalPages)
        // 章节 id 就是 order，阅读器/进度按它对上
        assertEquals(listOf("1", "2"), plan.chapters.map { it.id })
        assertEquals(listOf("第 1 话 前編", "第 2 话 後編"), plan.chapters.map { it.title })
        // 每话一个子目录，序号补零
        assertEquals(listOf("01-第 1 话 前編", "02-第 2 话 後編"), plan.chapters.map { it.dirName })
        assertEquals(12, plan.chapters[0].pages.size)
        assertEquals(12, plan.chapters[1].pages.size)
        // 页 URL 原样带过来（含 fake-image: 前缀），扩展名推不出来时留空、由 DownloadPage.extension() 兜底 jpg
        assertEquals("fake-image:/static/p1-1", plan.chapters[0].pages[0].url)
        assertNull(plan.chapters[0].pages[0].ext)
        assertEquals("jpg", plan.chapters[0].pages[0].extension())
        assertTrue(plan.chapters[1].pages.all { it.url.contains("/static/p2-") })
    }

    @Test
    fun planWithChapterOnlyReturnsThatChapter() = runBlocking {
        val downloader = PicacgDownloader { source(FakeHttp()) }

        assertEquals(listOf("2"), downloader.plan(galleryId, "2").chapters.map { it.id })
        assertEquals(listOf("1"), downloader.plan(galleryId, "1").chapters.map { it.id })
        try {
            downloader.plan(galleryId, "9")
            fail("没有第 9 话应该抛异常")
        } catch (e: SourceException) {
            assertTrue(e.message.orEmpty().contains("9"))
        }
    }

    @Test
    fun skippedChapterIsNotInDownloadPlan() = runBlocking {
        // 第 2 话页表 500：DownloadPlan 里只剩第 1 话，缺的那话由 loadPlan().skipped 交代
        val http = FakeHttp(fail = { path -> if (path.contains("/order/2/pages")) "boom" else null })
        val downloader = PicacgDownloader { source(http) }

        val plan = downloader.plan(galleryId, null)
        assertEquals(listOf("1"), plan.chapters.map { it.id })
        assertEquals(12, plan.totalPages)

        val full = downloader.loadPlan(galleryId)
        assertEquals(listOf(2), full.skipped.map { it.order })
    }

    @Test
    fun expiredLinkClassificationReusesReaderPolicy() {
        // 判据只有一份：阅读器那条链路的 isTokenExpired 只认 401/403，
        // 下载这边复用它，不另写一套（否则两边会岔成「阅读器能自愈、下载不能」）
        val downloader = PicacgDownloader { source(FakeHttp()) }
        assertTrue(downloader.isExpiredLink(DownloadHttpException(401, "https://img.example/p1.jpg")))
        assertTrue(downloader.isExpiredLink(DownloadHttpException(403, "https://img.example/p1.jpg")))
        assertFalse(downloader.isExpiredLink(DownloadHttpException(500, "https://img.example/p1.jpg")))
        assertFalse(downloader.isExpiredLink(java.io.IOException("timeout")))
    }

    @Test
    fun refreshChapterReturnsThatChaptersPages() = runBlocking {
        // 过期时只重取这一话，不是整本
        val downloader = PicacgDownloader { source(FakeHttp()) }
        val pages = downloader.refreshChapter(galleryId, "1")
        assertEquals(12, pages?.size)
        assertTrue(pages!!.all { it.url.isNotBlank() })

        // 不存在的页表拿不到：返回 null，让 runner 把这一页算失败
        val bad = PicacgDownloader(
            source = { source(FakeHttp(fail = { path -> if (path.contains("/order/2/pages")) "boom" else null })) },
        )
        assertEquals(null, bad.refreshChapter(galleryId, "2"))
    }

    @Test
    fun galleryEntityCarriesFullHexId() = runBlocking {
        val detail = source(FakeHttp()).detail(galleryId)
        val entity = picacgGalleryEntity(detail)

        assertEquals(SiteKey.PICACG, entity.site)
        // GID 是 60 bit 前缀，GID_TEXT 才是完整 id；下载任务/跳详情都读后者
        assertEquals(galleryId, entity.gidText)
        assertEquals(PicacgId.toLongGid(galleryId), entity.gid)
        assertTrue("gid 取前 15 位十六进制，编号放前面才不会都是 0：${entity.gid}", entity.gid > 0)
        assertEquals(detail.gallery.title, entity.title)
    }

    @Test
    fun planSkipsChaptersAlreadyDownloaded() = runBlocking {
        // 第 1 话下完了：整本再点一次只该下第 2 话，别把 12 张图重下一遍
        val plan = PicacgDownloader(
            source = { source(FakeHttp()) },
            completedChapters = { setOf("1") },
        ).plan(galleryId, null)

        assertEquals(listOf("2"), plan.chapters.map { it.id })
        // 分母仍是整本 24：暂停/继续后进度不能从 12/24 掉成 0/12
        assertEquals(24, plan.totalPages)
        assertEquals(12, plan.planPages)
        assertEquals("第 1 话已下完，进度起点是 12", 12, plan.bookDonePages)
    }

    @Test
    fun everyChapterDownloadedGivesEmptyPlan() = runBlocking {
        // 全下完 → 空计划，runner 会直接把任务结算成完成（不报错、不重下）
        val plan = PicacgDownloader(
            source = { source(FakeHttp()) },
            completedChapters = { setOf("1", "2") },
        ).plan(galleryId, null)

        assertTrue(plan.chapters.isEmpty())
        // 计划为空但整本页数还在：runner 据此结算成「已完成」，而不是当成 0 页失败
        assertEquals(24, plan.totalPages)
        assertEquals(24, plan.bookDonePages)
        assertEquals(0, plan.planPages)
    }

    @Test
    fun requestedChapterIsSkippedWhenAlreadyDownloaded() = runBlocking {
        val plan = PicacgDownloader(
            source = { source(FakeHttp()) },
            completedChapters = { setOf("2") },
        ).plan(galleryId, "2")

        assertTrue("已下完的话单点也不该重下", plan.chapters.isEmpty())
    }

    @Test
    fun halfDownloadedChapterIsNotSkipped() = runBlocking {
        // 只认「整话下完」；下了一半不在集合里，仍然要下发页表去续传
        val plan = PicacgDownloader(
            source = { source(FakeHttp()) },
            completedChapters = { emptySet() },
        ).plan(galleryId, "1")

        assertEquals(listOf("1"), plan.chapters.map { it.id })
        assertEquals(12, plan.totalPages)
    }

    @Test
    fun chapterRequestFromDetailPageIsUsedWhenRunnerPassesNull() = runBlocking {
        // runner 永远传 null，单话下载靠这个一次性选择
        PicacgChapterRequest.set(galleryId, "2")
        try {
            val plan = PicacgDownloader(
                source = { source(FakeHttp()) },
                completedChapters = { emptySet() },
            ).plan(galleryId, null)
            assertEquals(listOf("2"), plan.chapters.map { it.id })
        } finally {
            PicacgChapterRequest.clear(galleryId)
        }
    }

    @Test
    fun singleChapterBookIsUnaffected() = runBlocking {
        // eps 空 → 当单话本：整本一话，跳过逻辑照样生效
        val emptyEps = "{\"code\":200,\"message\":\"success\",\"data\":{\"eps\":{\"docs\":[],\"total\":0,\"page\":1,\"pages\":1}}}"
        val stub: (String) -> SourceResponse? = { path ->
            if (path.contains("/eps?")) SourceResponse(200, emptyEps.encodeToByteArray()) else null
        }
        val plan = PicacgDownloader(
            source = { source(FakeHttp(stub = stub)) },
            completedChapters = { emptySet() },
        ).plan(galleryId, null)

        assertEquals(1, plan.chapters.size)
        assertEquals("1", plan.chapters[0].id)
        assertEquals(12, plan.totalPages)

        // 下完之后再点整本：空计划
        val again = PicacgDownloader(
            source = { source(FakeHttp(stub = stub)) },
            completedChapters = { setOf("1") },
        ).plan(galleryId, null)
        assertTrue(again.chapters.isEmpty())
    }

    @Test
    fun fakeProvidesARealSingleChapterBook() = runBlocking {
        // 假数据里有一本没有章节表的（编号 101），设备上用它验「一本书只有一话」那条链路
        val singleId = PicacgFake.idOf(101)
        val detail = source(FakeHttp()).detail(singleId, includeRelated = false)

        assertTrue("编号 101 应该是单话本（eps 空）", detail.chapters.isEmpty())
        assertEquals(12, detail.pages.size)

        // 单话本整本下：一话、id 1、12 页
        val plan = PicacgDownloader(
            source = { source(FakeHttp()) },
            completedChapters = { emptySet() },
        ).plan(singleId, null)
        assertEquals(1, plan.chapters.size)
        assertEquals("1", plan.chapters[0].id)
        assertEquals(12, plan.totalPages)

        // 别的编号仍然是两话，别把假数据整体改成单话
        assertTrue(source(FakeHttp()).detail(PicacgFake.idOf(100), includeRelated = false).chapters.size == 2)
    }

    // ---------------------------------------------------------------- 假传输层

    private fun source(http: SourceHttp, signedIn: Boolean = true): PicacgSource = PicacgSource(
        http = http,
        session = if (signedIn) SIGNED_IN else SIGNED_OUT,
    )

    private class FakeHttp(
        private val fail: (String) -> String? = { null },
        /** 覆盖某个端点的响应（不为 null 就用它，不查假数据）。 */
        private val stub: (String) -> SourceResponse? = { null },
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
            stub(path)?.let { return it }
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
