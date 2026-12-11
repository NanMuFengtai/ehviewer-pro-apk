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
 * 手点只能证明这一版，把规则钉住，以后往抽屉里加页面不会再踩。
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
    fun everySiteCanRememberItsContentPages() {
        sites.forEach { site ->
            val items = navItemsOf(site)
            items.forEachIndexed { index, entry ->
                if (isContentNav(entry.direction)) {
                    val remembered = rememberedNavIndex(mapOf(site to index), site, items)
                    assertEquals("站点 $site 第 $index 项应该能被记住", index, remembered)
                }
            }
        }
    }

    @Test
    fun settingsIndexIsNeverReplayedAsStart() {
        sites.forEach { site ->
            val items = navItemsOf(site)
            val settingsIndex = items.indexOfFirst { it.direction == SettingsScreenDestination }
            assertTrue("站点 $site 抽屉里应该有设置", settingsIndex >= 0)
            assertNull(
                "站点 $site 记住了设置，start 会以设置重建 NavHost，返回栈被压成一层",
                rememberedNavIndex(mapOf(site to settingsIndex), site, items),
            )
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
        val items = navItemsOf(Sites.EH)
        assertNull(rememberedNavIndex(emptyMap(), Sites.EH, items))
    }
}
