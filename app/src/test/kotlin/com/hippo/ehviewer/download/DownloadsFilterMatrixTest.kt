package com.hippo.ehviewer.download

import com.ehviewer.core.database.model.DownloadArtist
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.database.model.GalleryEntity
import com.hippo.ehviewer.ui.screen.DownloadsFilterState
import com.hippo.ehviewer.ui.screen.take
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载页筛选矩阵：标签 / 画师 / 进行中 / 搜索 四个维度的组合，以及四种排序。
 *
 * 设备上逐项点一遍慢且容易点空（模拟器一次白屏就白测），所以把可判定的部分钉在单测里：
 * `take` 和 `SortMode.comparator` 都是纯函数，跑它们等价于点 UI 之后的过滤结果。
 * 设备实测只留「数量和抽屉徽标一致」这种需要看界面的部分。
 */
class DownloadsFilterMatrixTest {
    private fun download(
        gid: Long,
        label: String?,
        state: Int = DownloadInfo.STATE_FINISH,
        title: String = "规模测试 $gid",
        titleJpn: String? = null,
        tags: List<String>? = null,
        artists: List<String> = emptyList(),
        pages: Int = 20,
        time: Long = gid,
    ): DownloadInfo {
        val gallery = GalleryEntity(gid, "test-$gid", title, null, null, 1, null, null, 4.5f, null, pages, null, -1)
        gallery.titleJpn = titleJpn
        gallery.simpleTags = tags
        val info = DownloadInfo(gallery, "$gid-seed")
        info.label = label
        info.state = state
        info.time = time
        if (artists.isNotEmpty()) {
            info.artistInfoList = DownloadArtist.from(info.site, info.gid, artists)
        }
        return info
    }

    private val defaultBook = download(1, "默认", title = "默认本")
    private val labelABook = download(2, "标签A", title = "A本")
    private val labelBBook = download(3, "标签B", title = "B本")

    private fun DownloadsFilterState.takeAll(list: List<DownloadInfo>) = list.filter { take(it) }

    /** 三个标签各自只命中自己那一本；空标签 = 全部（老用户升级后的默认语义）。 */
    @Test
    fun customModeFiltersByLabel() {
        val all = listOf(defaultBook, labelABook, labelBBook)
        assertEquals(listOf(defaultBook), DownloadsFilterState(DownloadsFilterMode.CUSTOM, "默认").takeAll(all))
        assertEquals(listOf(labelABook), DownloadsFilterState(DownloadsFilterMode.CUSTOM, "标签A").takeAll(all))
        assertEquals(listOf(labelBBook), DownloadsFilterState(DownloadsFilterMode.CUSTOM, "标签B").takeAll(all))
        assertEquals(all, DownloadsFilterState(DownloadsFilterMode.CUSTOM, "").takeAll(all))
    }

    /** 画师模式：按名字命中；null 是「没有画师」那个桶，不是全部。 */
    @Test
    fun artistModeFiltersByArtist() {
        val artist0 = download(10, "默认", artists = listOf("画师0"))
        val artist1 = download(11, "默认", artists = listOf("画师1"))
        val noArtist = download(12, "默认")
        val all = listOf(artist0, artist1, noArtist)
        assertEquals(listOf(artist0), DownloadsFilterState(DownloadsFilterMode.ARTIST, "画师0").takeAll(all))
        assertEquals(listOf(artist1), DownloadsFilterState(DownloadsFilterMode.ARTIST, "画师1").takeAll(all))
        assertEquals(listOf(noArtist), DownloadsFilterState(DownloadsFilterMode.ARTIST, null).takeAll(all))
        assertEquals(all, DownloadsFilterState(DownloadsFilterMode.ARTIST, "").takeAll(all))
    }

    /** state = -1 是全部；指定某状态时只留同状态（下载中/失败/已完成各自成组）。 */
    @Test
    fun stateFilter() {
        val finished = download(20, "默认", state = DownloadInfo.STATE_FINISH)
        val running = download(21, "默认", state = DownloadInfo.STATE_DOWNLOAD)
        val failed = download(22, "默认", state = DownloadInfo.STATE_FAILED)
        val all = listOf(finished, running, failed)
        assertEquals(all, DownloadsFilterState(DownloadsFilterMode.CUSTOM, "", state = -1).takeAll(all))
        assertEquals(
            listOf(finished),
            DownloadsFilterState(DownloadsFilterMode.CUSTOM, "", state = DownloadInfo.STATE_FINISH).takeAll(all),
        )
        assertEquals(
            listOf(running),
            DownloadsFilterState(DownloadsFilterMode.CUSTOM, "", state = DownloadInfo.STATE_DOWNLOAD).takeAll(all),
        )
    }

    /** 搜索同时命中标题、日文标题、标签三者中的任意一个。 */
    @Test
    fun keywordMatchesTitleJpnAndTags() {
        val byTitle = download(30, "默认", title = "Cloud needle")
        val byTitleJpn = download(31, "默认", title = "unused", titleJpn = "雲の針")
        val byTag = download(32, "默认", title = "unused2", tags = listOf("巨乳", "學姐"))
        val all = listOf(byTitle, byTitleJpn, byTag)
        assertEquals(listOf(byTitle), DownloadsFilterState(DownloadsFilterMode.CUSTOM, "", keyword = "needle").takeAll(all))
        assertEquals(listOf(byTitleJpn), DownloadsFilterState(DownloadsFilterMode.CUSTOM, "", keyword = "雲の針").takeAll(all))
        assertEquals(listOf(byTag), DownloadsFilterState(DownloadsFilterMode.CUSTOM, "", keyword = "學姐").takeAll(all))
        // 大小写不敏感
        assertEquals(listOf(byTitle), DownloadsFilterState(DownloadsFilterMode.CUSTOM, "", keyword = "CLOUD").takeAll(all))
        // 空关键词 = 不过滤
        assertEquals(all, DownloadsFilterState(DownloadsFilterMode.CUSTOM, "", keyword = "").takeAll(all))
    }

    /** 三个条件同时生效：标签 + 状态 + 关键词，任一不满足就出局。 */
    @Test
    fun allConditionsCombine() {
        val hit = download(40, "标签A", state = DownloadInfo.STATE_FINISH, title = "目标本")
        val wrongLabel = download(41, "标签B", state = DownloadInfo.STATE_FINISH, title = "目标本")
        val wrongState = download(42, "标签A", state = DownloadInfo.STATE_FAILED, title = "目标本")
        val wrongKeyword = download(43, "标签A", state = DownloadInfo.STATE_FINISH, title = "别的本")
        val all = listOf(hit, wrongLabel, wrongState, wrongKeyword)
        val state = DownloadsFilterState(DownloadsFilterMode.CUSTOM, "标签A", DownloadInfo.STATE_FINISH, "目标")
        assertEquals(listOf(hit), state.takeAll(all))
    }

    /** 排序：时间正/倒序、gid 正/倒序、页数（页数相同再按时间倒序）。 */
    @Test
    fun sortModesOrder() {
        val a = download(1, "默认", title = "B", pages = 30, time = 100)
        val b = download(2, "默认", title = "A", pages = 10, time = 300)
        val c = download(3, "默认", title = "C", pages = 20, time = 200)
        val list = listOf(a, b, c)

        fun sorted(mode: SortMode) = list.sortedWith(mode.comparator()).map { it.gid }

        assertEquals(listOf(1L, 3L, 2L), sorted(SortMode(SortMode.Field.TIME, SortMode.Order.ASC)))
        assertEquals(listOf(2L, 3L, 1L), sorted(SortMode(SortMode.Field.TIME, SortMode.Order.DESC)))
        assertEquals(listOf(1L, 2L, 3L), sorted(SortMode(SortMode.Field.GID, SortMode.Order.ASC)))
        assertEquals(listOf(3L, 2L, 1L), sorted(SortMode(SortMode.Field.GID, SortMode.Order.DESC)))
        assertEquals(listOf(2L, 3L, 1L), sorted(SortMode(SortMode.Field.PAGES, SortMode.Order.ASC)))
        assertEquals(listOf(1L, 3L, 2L), sorted(SortMode(SortMode.Field.PAGES, SortMode.Order.DESC)))
        // TITLE 排序走 EhUtils.getSuitableTitle，它初始化要 Android 资源（JVM 单测里
        // ExceptionInInitializerError），这两条只能在设备上验，不在这里假装过。
    }

    /** 页数相同时再按时间倒序：保证顺序稳定，不会因为相等而抖来抖去。 */
    @Test
    fun pagesSortBreaksTieByTimeDesc() {
        val older = download(50, "默认", pages = 10, time = 100)
        val newer = download(51, "默认", pages = 10, time = 500)
        val list = listOf(older, newer)
        assertEquals(
            listOf(51L, 50L),
            list.sortedWith(SortMode(SortMode.Field.PAGES, SortMode.Order.ASC).comparator()).map { it.gid },
        )
    }

    /** 排序 flag 和 SortMode 往返一致（设置存的是 flag，读错一位就会变成别的排序）。 */
    @Test
    fun sortFlagRoundTrip() {
        SortMode.All.forEach { mode ->
            assertEquals(mode, SortMode.from(mode.flag))
        }
    }

    /** 分组模式（先按标签分组）仍然保留组内排序。 */
    @Test
    fun groupByLabelKeepsInnerOrder() {
        val a = download(60, "标签B", title = "x", time = 200)
        val b = download(61, "标签A", title = "y", time = 100)
        val c = download(62, "标签A", title = "z", time = 300)
        val list = listOf(a, b, c)
        val mode = SortMode(SortMode.Field.TIME, SortMode.Order.ASC, groupByDownloadLabel = true)
        assertEquals(listOf(61L, 62L, 60L), list.sortedWith(mode.comparator()).map { it.gid })
    }

    /** 标签和画师两组可选值的模式不能弄反：CUSTOM 比标签名，ARTIST 比画师名。 */
    @Test
    fun customAndArtistAreNotInterchangeable() {
        val info = download(70, "标签A", artists = listOf("画师0"))
        assertTrue(DownloadsFilterState(DownloadsFilterMode.CUSTOM, "标签A").take(info))
        assertFalse(DownloadsFilterState(DownloadsFilterMode.CUSTOM, "画师0").take(info))
        assertTrue(DownloadsFilterState(DownloadsFilterMode.ARTIST, "画师0").take(info))
        assertFalse(DownloadsFilterState(DownloadsFilterMode.ARTIST, "标签A").take(info))
    }
}
