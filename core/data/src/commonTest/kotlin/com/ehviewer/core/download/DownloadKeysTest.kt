package com.ehviewer.core.download

import com.ehviewer.core.model.SiteKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class DownloadKeysTest {
    @Test
    fun `两个站点同一个 gid 得到不同 key`() {
        // 这是 M5 的核心性质：hiro 和 E 站撞号是迟早的事，不能互相顶掉
        assertNotEquals(
            DownloadKeys.of(SiteKey.EH, 100),
            DownloadKeys.of(SiteKey.HITOMI, 100),
        )
    }

    @Test
    fun `同站同 gid 稳定`() {
        assertEquals(DownloadKeys.of(SiteKey.EH, 100), DownloadKeys.of(SiteKey.EH, 100))
    }

    @Test
    fun `四个已知站点互不相同`() {
        val keys = SiteKey.all.map { DownloadKeys.of(it, 42) }.toSet()
        assertEquals(SiteKey.all.size, keys.size)
    }

    @Test
    fun `parse 能还原`() {
        assertEquals(SiteKey.EH to 100L, DownloadKeys.parse("eh:100"))
        assertEquals(SiteKey.HITOMI to 0L, DownloadKeys.parse("hitomi:0"))
    }

    @Test
    fun `parse 遇到坏格式返回 null`() {
        assertNull(DownloadKeys.parse(""))
        assertNull(DownloadKeys.parse("eh"))
        assertNull(DownloadKeys.parse(":100"))
        assertNull(DownloadKeys.parse("eh:"))
        assertNull(DownloadKeys.parse("eh:abc"))
    }
}
