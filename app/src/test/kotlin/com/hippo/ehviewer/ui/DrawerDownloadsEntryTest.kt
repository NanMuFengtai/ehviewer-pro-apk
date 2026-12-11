package com.hippo.ehviewer.ui

import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.ui.destinations.DownloadsScreenDestination
import com.hippo.ehviewer.ui.destinations.NhentaiDownloadsScreenDestination
import com.hippo.ehviewer.ui.destinations.SettingsScreenDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 抽屉里「下载」入口。
 *
 * 为什么值得单测：下载页入口原来只挂在 E 站抽屉，哔咔/hitomi/绅士漫画在自己的抽屉里
 * 找不到下载页——下完东西回去看不到卡片，质检连着两轮卡在这里。
 * 手点只能验证「我这一台这一版」，把入口列表本身钉住，以后加站点不会又漏。
 */
class DrawerDownloadsEntryTest {

    /** 用页面目的地判断，别看 label：三个站点共用同一个 DownloadsScreen。 */
    private fun hasSharedDownloads(site: Int) = navItemsOf(site).any { it.direction == DownloadsScreenDestination }

    @Test
    fun multiSourceSitesExposeTheSharedDownloadsPage() {
        assertTrue("哔咔抽屉应该有下载入口", hasSharedDownloads(Sites.PICACG))
        assertTrue("hitomi 抽屉应该有下载入口", hasSharedDownloads(Sites.HITOMI))
        assertTrue("绅士漫画抽屉应该有下载入口", hasSharedDownloads(Sites.HTMANGA))
        // E 站本来就有，别在加入口时把它弄丢
        assertTrue("E 站抽屉应该有下载入口", hasSharedDownloads(Sites.EH))
    }

    @Test
    fun nhentaiKeepsItsOwnDownloadsPage() {
        // nhentai 有自己的下载页（另一套数据），不能顺手换成共用的那个
        val entries = navItemsOf(Sites.NHENTAI)
        assertTrue(entries.any { it.direction == NhentaiDownloadsScreenDestination })
        assertFalse(entries.any { it.direction == DownloadsScreenDestination })
    }

    @Test
    fun picacgFavoritesFollowLoginButDownloadsDoNot() {
        val signedIn = navItemsOf(Sites.PICACG, picacgSignedIn = true)
        val signedOut = navItemsOf(Sites.PICACG, picacgSignedIn = false)

        // 收藏是登录后才有的能力（用文案资源判断：目的地是同一个 object，靠 route 串判断太脆）
        fun hasFavorites(entries: Array<DrawerEntry>) = entries.any { it.label == R.string.picacg_favorites }
        assertTrue("登录后抽屉里应该有收藏", hasFavorites(signedIn))
        assertFalse("未登录不该给收藏入口（点进去只有一句去登录）", hasFavorites(signedOut))

        // 下载不依赖登录：没登录也能看自己下过什么
        assertTrue(signedIn.any { it.direction == DownloadsScreenDestination })
        assertTrue(signedOut.any { it.direction == DownloadsScreenDestination })
    }

    @Test
    fun noDrawerCarriesSettingsAsAnEntry() {
        // 设置已经收成抽屉左下角的一个纯图标按钮，不再占导航行。
        // 这条同时钉住老 bug：设置一旦混进入口列表，它就会参与 start 计算。
        listOf(Sites.EH, Sites.NHENTAI, Sites.PICACG, Sites.HITOMI, Sites.HTMANGA).forEach { site ->
            val entries = navItemsOf(site)
            assertFalse("站点 $site 的抽屉里不该再有设置行", entries.any { it.direction == SettingsScreenDestination })
            assertTrue("站点 $site 的抽屉不该空", entries.isNotEmpty())
        }
    }

    private companion object {
        val Sites = com.hippo.ehviewer.Sites
    }
}
