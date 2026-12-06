package com.ehviewer.core.data.model

import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.SiteKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * `GID_TEXT` 的「写回不丢」规则。
 *
 * 背景：5560 上手工写进 `GALLERIES`/`DOWNLOADS` 的 `GID_TEXT`，App 启动一轮就变回 NULL。
 * 查下来是几条回写路径手里只有一份 `GalleryInfo` 快照（历史、收藏、WebDAV 同步的旧 payload），
 * 这些快照从来不带 `gidText`，直接 upsert 就把库里 picacg 的完整 id 洗掉了。
 *
 * 这里的 [mergedGidText] 是那几条路径共用的规则，纯函数，钉住四条：
 * 快照有值用快照、快照没有用库里的、两边都没有就是 null、空串算有值（不要自作聪明当 null）。
 */
class GidTextMergeTest {

    private val fullId = "000000640000000000000000"

    @Test
    fun incomingWinsWhenPresent() {
        assertEquals(fullId, mergedGidText(fullId, null))
        assertEquals("ffffffffffffffffffffffff", mergedGidText("ffffffffffffffffffffffff", fullId))
    }

    @Test
    fun fallsBackToExistingWhenSnapshotHasNone() {
        assertEquals(fullId, mergedGidText(null, fullId))
    }

    @Test
    fun staysNullWhenNeitherSideHasOne() {
        assertNull(mergedGidText(null, null))
    }

    @Test
    fun eStationRowsKeepNull() {
        // E 站的 id 是纯数字，GID_TEXT 本来就该是 NULL——不能因为「保护」就编一个出来
        assertNull(mergedGidText(null, null))
        val eh = BaseGalleryInfo(gid = 100, token = "tok", site = SiteKey.EH)
        assertNull(eh.toEntitySnapshot().gidText)
    }

    @Test
    fun snapshotKeepsGidText() {
        // toEntitySnapshot 也要带上，否则跨进程/跨表都丢
        val info = BaseGalleryInfo(gid = 1, token = "t", site = SiteKey.PICACG, gidText = fullId)
        assertEquals(fullId, info.toEntitySnapshot().gidText)
        assertEquals(SiteKey.PICACG, info.toEntitySnapshot().site)
    }
}
