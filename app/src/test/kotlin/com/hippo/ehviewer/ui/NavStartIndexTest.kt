package com.hippo.ehviewer.ui

import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.ui.destinations.SettingsScreenDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 抽屉「上次停在哪一页」的准入规则。
 *
 * 为什么要钉：1.0.41 上设置页返回键失灵、检查更新页返回直接退到桌面。
 * 根因不是转场也不是返回键，而是点「设置」时把设置也写进了 lastNavIndex，
 * 这个值又参与 NavHost 的 start 计算 —— NavHost 以「设置」为图起点重建，
 * 返回栈只剩一层，popBackStack() 无事可做，系统返回键就退应用。
 * 现在设置已经收成抽屉左下角的齿轮按钮，不占导航行；下面两条一起兜住：
 * 设置不许回到入口列表，且就算回来了也不会被当成起点。
 */
class NavStartIndexTest {

    private val sites = listOf(
        Sites.EH,
        Sites.NHENTAI,
        Sites.PICACG,
        Sites.HITOMI,
        Sites.HTMANGA,
    )

    @Test
    fun settingsIsNotAContentPage() {
        assertFalse("设置不能参与 start 计算", isContentNav(SettingsScreenDestination))
    }

    @Test
    fun noDrawerCarriesSettingsAsAnEntry() {
        sites.forEach { site ->
            val items = navItemsOf(site)
            assertEquals(
                "站点 $site 的抽屉里不该再有设置行（设置是左下角齿轮按钮）",
                -1,
                items.indexOfFirst { it.direction == SettingsScreenDestination },
            )
        }
    }

    @Test
    fun everySiteCanRememberItsContentPages() {
        sites.forEach { site ->
            val items = navItemsOf(site)
            items.forEachIndexed { index, entry ->
                if (isContentNav(entry.direction)) {
                    assertEquals("站点 $site 第 $index 项应该能被记住", index, rememberedNavIndex(mapOf(site to index), site, items))
                }
            }
        }
    }

    @Test
    fun legacySettingsIndexIsNeverReplayedAsStart() {
        sites.forEach { site ->
            val items = navItemsOf(site)
            // 假设某个旧状态把「最后一项」当成了设置记下来
            val legacyIndex = items.lastIndex
            val remembered = rememberedNavIndex(mapOf(site to legacyIndex), site, items)
            if (remembered != null) {
                assertTrue(
                    "站点 $site 记住的最后一项必须是内容页，不能是设置",
                    isContentNav(items[remembered].direction),
                )
            }
        }
    }

    @Test
    fun outOfRangeIndexFallsBackInsteadOfCrashing() {
        sites.forEach { site ->
            val items = navItemsOf(site)
            assertNull(rememberedNavIndex(mapOf(site to 99), site, items))
            assertNull(rememberedNavIndex(mapOf(site to -1), site, items))
        }
    }

    @Test
    fun unknownSiteHasNoMemory() {
        assertNull(rememberedNavIndex(emptyMap(), Sites.EH, navItemsOf(Sites.EH)))
    }
}
