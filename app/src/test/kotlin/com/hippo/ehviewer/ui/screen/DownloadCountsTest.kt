package com.hippo.ehviewer.ui.screen

import com.ehviewer.core.database.model.DownloadArtist
import com.ehviewer.core.database.model.DownloadEntity
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.database.model.GalleryEntity
import com.hippo.ehviewer.download.DownloadsFilterMode
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 下载页计数口径。
 *
 * 书虫踩出来的：侧边栏「全部 [101]」、列表 109 本，差的 8 本没有标签——
 * 计数走数据库聚合，列表走内存列表，两套源。这里钉住「一份口径」：
 * 无标签归 null 桶、各桶之和严格等于全部。
 */
class DownloadCountsTest {

    private fun info(label: String?, artist: String? = null, title: String = "测试") = DownloadInfo(
        galleryInfo = GalleryEntity(
            gid = 1L,
            token = "",
            title = title,
            titleJpn = null,
            thumbKey = null,
            category = 0,
            posted = null,
            uploader = null,
            rating = 0f,
            simpleTags = null,
            pages = 1,
            simpleLanguage = null,
            favoriteSlot = 0,
        ),
        dirname = null,
        artistInfoList = artist?.let { listOf(DownloadArtist(site = "eh", gid = 1L, artist = it)) } ?: emptyList(),
        downloadInfo = DownloadEntity(gid = 1L, site = "eh", label = label),
    )

    @Test
    fun `有标签和无标签混合时各桶之和等于全部`() {
        val infos = listOf(
            info("A"),
            info("A"),
            info("B"),
            info(null),
            info(null),
            info(null),
        )
        val counts = downloadCounts(infos)
        assertEquals(6, counts.total)
        assertEquals(2, counts.byLabel["A"])
        assertEquals(1, counts.byLabel["B"])
        assertEquals("无标签的 3 本要进 null 桶（界面的「默认」）", 3, counts.byLabel[null])
        assertEquals("各桶之和必须等于全部", counts.total, counts.byLabel.values.sum())
    }

    @Test
    fun `全部无标签`() {
        val counts = downloadCounts(listOf(info(null), info(null)))
        assertEquals(2, counts.total)
        assertEquals(2, counts.byLabel[null])
        assertEquals(counts.total, counts.byLabel.values.sum())
    }

    @Test
    fun `全部有标签时没有 null 桶`() {
        val counts = downloadCounts(listOf(info("A"), info("A"), info("B")))
        assertEquals(3, counts.total)
        assertEquals(2, counts.byLabel["A"])
        assertEquals(1, counts.byLabel["B"])
        assertEquals("没有无标签行就不该冒出 null 桶", null, counts.byLabel[null])
        assertEquals(counts.total, counts.byLabel.values.sum())
    }

    @Test
    fun `空列表全 0`() {
        val counts = downloadCounts(emptyList())
        assertEquals(0, counts.total)
        assertEquals(0, counts.byLabel.values.sum())
    }

    @Test
    fun `搜索后计数只数看得见的`() {
        val infos = listOf(
            info("A", title = "规模测试 99"),
            info("A", title = "规模测试 98"),
            info(null, title = "规模测试 99"),
        )
        val filter = DownloadsFilterState(mode = DownloadsFilterMode.CUSTOM, label = "", keyword = "99")
        val counts = downloadCounts(infos, filter)
        assertEquals(2, counts.total)
        assertEquals(counts.total, counts.byLabel.values.sum())
        assertEquals(1, counts.byLabel["A"])
        assertEquals(1, counts.byLabel[null])
    }

    @Test
    fun `按标签筛选后计数与列表一致`() {
        val infos = listOf(info("A"), info("A"), info(null))
        val onlyNull = DownloadsFilterState(mode = DownloadsFilterMode.CUSTOM, label = null)
        assertEquals(1, downloadCounts(infos, onlyNull).total)
        val all = DownloadsFilterState(mode = DownloadsFilterMode.CUSTOM, label = "")
        assertEquals(3, downloadCounts(infos, all).total)
    }

    @Test
    fun `一本多画师各算一次，无画师进 null 桶`() {
        val infos = listOf(
            info("A", artist = "画师甲"),
            info("A", artist = "画师甲"),
            info(null, artist = null),
        )
        val artists = artistCounts(infos)
        assertEquals(2, artists["画师甲"])
        assertEquals(1, artists[null])
        // 画师维度和标签维度不同：一本书多画师会被各算一次，所以这里不要求等于总条数
        assertEquals(3, artists.values.sum())
    }
}
