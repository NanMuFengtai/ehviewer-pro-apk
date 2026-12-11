package com.hippo.ehviewer.ui

import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.model.SiteKey
import com.hippo.ehviewer.Sites
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 抽屉「下载」入口右侧的徽标。
 *
 * 规则就三条，但都是「看一眼就知道对不对」的东西，写下来比在设备上反复截图便宜：
 * 空状态不显示、有进行中优先显示 `N 下载中`、否则显示总数。
 */
class DownloadDrawerBadgeTest {

    // ---------------- 文案构造

    @Test
    fun emptyDownloadsShowNoBadge() {
        // 挂个 0 比不显示更吵，空状态必须什么都不挂
        assertNull(drawerDownloadBadge(downloading = 0, total = 0))
    }

    @Test
    fun finishedOnlyShowsTotal() {
        assertEquals("3", drawerDownloadBadge(downloading = 0, total = 3))
    }

    @Test
    fun downloadingWinsOverTotal() {
        assertEquals("2 下载中", drawerDownloadBadge(downloading = 2, total = 5))
    }

    @Test
    fun allDownloadingStillReadsAsDownloading() {
        // 3 条都在下：显示「3 下载中」而不是干巴巴的「3」
        assertEquals("3 下载中", drawerDownloadBadge(downloading = 3, total = 3))
    }

    // ---------------- 计数

    @Test
    fun countsOnlyCurrentSite() {
        val list = listOf(
            info(SiteKey.PICACG, DownloadInfo.STATE_DOWNLOAD),
            info(SiteKey.PICACG, DownloadInfo.STATE_FINISH),
            info(SiteKey.EH, DownloadInfo.STATE_DOWNLOAD),
            info(SiteKey.HITOMI, DownloadInfo.STATE_FINISH),
        )
        // 哔咔抽屉只数哔咔的：1 条进行中 + 1 条完成
        assertEquals(1 to 2, countDrawerDownloads(list, SiteKey.PICACG))
        assertEquals(1 to 1, countDrawerDownloads(list, SiteKey.EH))
        assertEquals(0 to 1, countDrawerDownloads(list, SiteKey.HITOMI))
        assertEquals(0 to 0, countDrawerDownloads(list, SiteKey.HTMANGA))
    }

    @Test
    fun waitingCountsAsDownloading() {
        // STATE_WAIT 是排队中，也算「进行中」——不然用户点完下载看到的还是总数，没有反馈
        val list = listOf(
            info(SiteKey.PICACG, DownloadInfo.STATE_WAIT),
            info(SiteKey.PICACG, DownloadInfo.STATE_FINISH),
        )
        assertEquals(1 to 2, countDrawerDownloads(list, SiteKey.PICACG))
    }

    @Test
    fun failedIsNotDownloading() {
        val list = listOf(info(SiteKey.PICACG, DownloadInfo.STATE_FAILED))
        assertEquals(0 to 1, countDrawerDownloads(list, SiteKey.PICACG))
    }

    // ---------------- 入口构造

    @Test
    fun downloadsAreASingleGlobalEntryNow() {
        // 六源各自的下载入口已经合并成抽屉顶部一条全局入口，各源列表里不该再有
        val expected = downloadDrawerEntry()
        listOf(Sites.EH, Sites.PICACG, Sites.HITOMI, Sites.HTMANGA, Sites.NHENTAI).forEach { site ->
            assertTrue(
                "站点 $site 的入口列表里不该再有下载行（已收进全局入口）",
                navItemsOf(site).none { it.direction == expected.direction },
            )
        }
    }

    @Test
    fun labelLessDownloadsCountTowardsSiteTotal() {
        // 徽标和列表必须同一口径：无标签的行也在列表里，就得算进站点总数
        val infos = listOf(
            info(SiteKey.PICACG, DownloadInfo.STATE_FINISH),
            info(SiteKey.PICACG, DownloadInfo.STATE_FINISH),
            info(SiteKey.HITOMI, DownloadInfo.STATE_FINISH),
        )
        val (active, total) = countDrawerDownloads(infos, SiteKey.PICACG)
        assertEquals(0, active)
        assertEquals("按站点数应等于该站在列表里的条数", infos.count { it.site == SiteKey.PICACG }, total)
    }

    private fun info(site: String, state: Int): DownloadInfo {
        val entity = GalleryEntity(
            gid = 1,
            token = "",
            title = "t",
            titleJpn = null,
            thumbKey = null,
            category = 0,
            posted = null,
            uploader = null,
            rating = 0f,
            simpleTags = null,
            pages = 0,
            simpleLanguage = null,
            favoriteSlot = -1,
            site = site,
        )
        return DownloadInfo(galleryInfo = entity, dirname = null).also { it.downloadInfo.state = state }
    }
}
