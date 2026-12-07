package com.hippo.ehviewer.download

import com.ehviewer.core.database.model.DownloadArtist
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.database.model.GalleryEntity
import com.hippo.ehviewer.ui.screen.DownloadsFilterState
import com.hippo.ehviewer.ui.screen.take
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「库里明明有下载，下载页却是空的」那类问题。
 *
 * 过滤状态里的标签来自 DataStore 的 `recent_download_label`：**没设置过是 null**，
 * 而 null 在过滤语义里是「没有标签 / 没有画师」那个桶，不是「全部」。
 * 于是首帧就是空页，重启也一样。
 */
class DownloadFilterLabelTest {
    private fun download(label: String?, artists: List<String> = emptyList()): DownloadInfo {
        val gallery = GalleryEntity(17, "test", "Cloud needle", "", null, 0, null, null, 0f, null, 1, null, -2)
        val info = DownloadInfo(gallery, "17-Cloud needle")
        info.label = label
        if (artists.isNotEmpty()) {
            info.artistInfoList = DownloadArtist.from(info.site, info.gid, artists)
        }
        return info
    }

    /** 修复前 null 原样进过滤状态 =「没有标签」桶，带「默认」标签的下载一条都不显示。 */
    @Test
    fun unsetLabelFallsBackToAll() {
        assertFalse(DownloadsFilterState(DownloadsFilterMode.CUSTOM, null).take(download("默认")))
        assertTrue(DownloadsFilterState(DownloadsFilterMode.CUSTOM, initialDownloadLabel(null)).take(download("默认")))
    }

    /** ARTIST 模式的默认值同样会落到「未知画师」，有画师的下载也被滤掉。 */
    @Test
    fun unsetLabelDoesNotLandInUnknownArtistBucket() {
        val withArtist = download("默认", artists = listOf("artist"))
        assertFalse(DownloadsFilterState(DownloadsFilterMode.ARTIST, null).take(withArtist))
        assertTrue(DownloadsFilterState(DownloadsFilterMode.ARTIST, initialDownloadLabel(null)).take(withArtist))
    }

    @Test
    fun savedLabelIsKept() {
        assertEquals("默认", initialDownloadLabel("默认"))
        assertEquals("", initialDownloadLabel(""))
        assertEquals("", initialDownloadLabel(null))
    }

    /** 标签被删/换库之后，旧名字不能再把整页锁死。 */
    @Test
    fun missingLabelFallsBackToAll() {
        assertEquals("", sanitizeDownloadLabel("已经删掉的标签", listOf("默认")))
        assertEquals("", sanitizeDownloadLabel("旧标签", listOf("默认", "收藏")))
        // 库里一个标签都没有（不是「还没读到」，调用方保证数据已就绪）：也要回「全部」，
        // 否则 prefs 里留着一个旧名字就永远空页
        assertEquals("", sanitizeDownloadLabel("旧标签", emptyList()))
    }

    /** ARTIST 模式：真实画师不能被清掉（用错一组可选值就会误清）。 */
    @Test
    fun realArtistIsKeptInArtistMode() {
        val artists = setOf("某画师", "another")
        assertEquals("某画师", sanitizeDownloadLabel("某画师", artists))
        assertEquals("", sanitizeDownloadLabel("默认", artists))
    }

    /** 合法标签、空串、以及用户主动选的未分类桶都不该被改。 */
    @Test
    fun validLabelAndNullBucketAreKept() {
        assertEquals("默认", sanitizeDownloadLabel("默认", listOf("默认", "收藏")))
        assertNull(sanitizeDownloadLabel(null, listOf("默认")))
        assertEquals("", sanitizeDownloadLabel("", listOf("默认")))
    }
}
