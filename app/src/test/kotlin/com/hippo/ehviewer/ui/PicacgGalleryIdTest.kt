package com.hippo.ehviewer.ui

import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.picacg.PicacgId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 下载页 → 阅读器/详情页的 picacg id 解析。
 *
 * 这条错了的后果很直接：拿 60 bit 前缀去请求会 404，读本地也匹配不到下载目录
 * （下载目录按 gid+书名、页文件按子目录名，前缀跟真实 id 不是一回事）。
 */
class PicacgGalleryIdTest {

    private val fullId = "000000640000000000000000"
    private val gid = 26843545600L // 100 << 28，PicacgId 的前缀

    @Test
    fun prefersFullIdFromAnyGalleryInfo() {
        // DownloadInfo 也是 BaseGalleryInfo 的实现，gidText 靠委托拿得到
        val info = BaseGalleryInfo(site = SiteKey.PICACG, gid = gid, gidText = fullId)
        assertEquals(fullId, picacgGalleryId(info))
    }

    @Test
    fun fallsBackToPrefixWhenGidTextMissing() {
        val info = BaseGalleryInfo(site = SiteKey.PICACG, gid = gid)
        assertEquals(PicacgId.prefixOf(gid), picacgGalleryId(info))
        assertEquals("00000064", PicacgId.prefixOf(gid).substring(0, 8))
    }

    @Test
    fun zeroGidWithoutIdGivesNull() {
        // 没有 id 的条目（比如还没下载过的收藏）不要凭空造一个 id 出去
        assertNull(picacgGalleryId(BaseGalleryInfo(site = SiteKey.PICACG, gid = 0)))
    }
}
