package com.hippo.ehviewer.download.source

import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.database.model.GalleryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 批量下载的「站点 + gid」句柄。
 *
 * 这组测试钉的是质检踩出来的那个 bug：下载页 FAB 的「开始/暂停」只传 `LongArray`，
 * 而 `startRangeDownload(gidList)` 只会去 E 站查，哔咔/hitomi 的条目全被 `mapNotNull` 滤成空表，
 * 点下去什么都不发生（logcat 只留一句 `Background started FGS: act=start_range`）。
 * 站点必须跟着 gid 一起走。
 */
class RangeKeysTest {

    private fun info(site: String, gid: Long) = DownloadInfo(
        galleryInfo = GalleryEntity(
            gid = gid,
            token = "",
            title = "测试",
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
            site = site,
        ),
        dirname = null,
    )

    @Test
    fun `站点跟着 gid 走`() {
        val keys = rangeKeysOf(listOf(info("picacg", 26843545600L), info("hitomi", 4383139L)))
        assertEquals(listOf("picacg:26843545600", "hitomi:4383139"), keys)
        assertEquals(listOf("picacg" to 26843545600L, "hitomi" to 4383139L), parseRangeKeys(keys))
    }

    @Test
    fun `两站同 gid 不会互相覆盖`() {
        // E 站和别的站完全可以有相同的数字 gid
        val keys = rangeKeysOf(listOf(info("eh", 100L), info("picacg", 100L)))
        assertEquals(setOf("eh:100", "picacg:100"), keys.toSet())
    }

    @Test
    fun `重复条目去重`() {
        val one = info("picacg", 42L)
        assertEquals(listOf("picacg:42"), rangeKeysOf(listOf(one, one)))
    }

    @Test
    fun `坏键跳过不影响整批`() {
        assertNull(parseRangeKey("没有冒号"))
        assertNull(parseRangeKey("picacg:"))
        assertNull(parseRangeKey(":42"))
        assertNull(parseRangeKey("picacg:abc"))
        assertEquals(
            listOf("picacg" to 7L),
            parseRangeKeys(listOf("坏键", "picacg:7", "hitomi:x")),
        )
    }
}
