package com.hippo.ehviewer.favorites

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ehviewer.core.model.SiteKey
import com.hippo.ehviewer.EhDB
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 收藏双写的落地验证：**真库、真 Room**，跑在设备上。
 *
 * 为什么不放 hostTest：`EhDB` 走 Room 生成的代码，主机的纯 JVM 测试起不来库
 * （历史聚合那边也是同一个限制）。这条必须在设备上跑，才算真的验过。
 *
 * 用固定的测试 gid（9999xx），跑完自己清掉，不污染用户数据。
 */
@RunWith(AndroidJUnit4::class)
class LocalFavoriteMirrorTest {

    private val site = SiteKey.JM
    private val gid = 999_001L

    @After
    fun cleanUp() = runBlocking {
        EhDB.unmirrorLocalFavorite(site, gid)
    }

    @Test
    fun mirrorWritesLocalCopyAndAppearsInMergedList() = runBlocking {
        assertFalse("测试前不该已有这条", EhDB.containLocalFavorites(site, gid))

        EhDB.mirrorLocalFavorite(
            site = site,
            gid = gid,
            gidText = gid.toString(),
            title = "镜像测试",
            thumbKey = null,
        )

        assertTrue("双写后本地应该有这条", EhDB.containLocalFavorites(site, gid))
        val all = EhDB.localFavoritesAll()
        val hit = all.firstOrNull { it.site == site && it.gid == gid }
        assertTrue("合并收藏列表里要能读到这条", hit != null)
        assertTrue("标题要跟着写进去，不能是空", hit?.title == "镜像测试")
    }

    @Test
    fun mirrorIsIdempotent() = runBlocking {
        repeat(3) {
            EhDB.mirrorLocalFavorite(site, gid, gid.toString(), "镜像测试", null)
        }
        val count = EhDB.localFavoritesAll().count { it.site == site && it.gid == gid }
        assertTrue("重复收藏不该在列表里出现多条，实际 $count 条", count == 1)
    }

    @Test
    fun unmirrorRemovesFromMergedList() = runBlocking {
        EhDB.mirrorLocalFavorite(site, gid, gid.toString(), "镜像测试", null)
        assertTrue(EhDB.containLocalFavorites(site, gid))

        EhDB.unmirrorLocalFavorite(site, gid)

        assertFalse(EhDB.containLocalFavorites(site, gid))
        assertTrue(
            "取消收藏后合并列表里不该再有它",
            EhDB.localFavoritesAll().none { it.site == site && it.gid == gid },
        )
    }
}
