package com.hippo.ehviewer.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 统一快捷条的顺序与置灰语义。
 *
 * 这两条是用户 12-11 明确点名的（「五个源都合并」「没有对应能力时置灰而不是消失」），
 * 而且顺序一旦被某个页面改掉，五处就不统一了 —— 用手写的列表最容易漂移，所以在纯函数上钉死。
 */
class QuickActionBarTest {
    private fun five() = buildQuickActions(
        favoriteLabel = "收藏",
        downloadLabel = "下载",
        shareLabel = "分享",
        switchSourceLabel = "换源",
        detailLabel = "详情",
    )

    @Test
    fun fixedOrderIsFavoriteDownloadShareSwitchSourceDetail() {
        assertEquals(
            listOf(
                QuickActionId.FAVORITE,
                QuickActionId.DOWNLOAD,
                QuickActionId.SHARE,
                QuickActionId.SWITCH_SOURCE,
                QuickActionId.DETAIL,
            ),
            five().map { it.id },
        )
    }

    @Test
    fun labelsBindToTheirOwnAction() {
        // 换位置就是换文案：收藏的文案不能跑到下载上
        val actions = five().associate { it.id to it.label }
        assertEquals("收藏", actions[QuickActionId.FAVORITE])
        assertEquals("下载", actions[QuickActionId.DOWNLOAD])
        assertEquals("分享", actions[QuickActionId.SHARE])
        assertEquals("换源", actions[QuickActionId.SWITCH_SOURCE])
        assertEquals("详情", actions[QuickActionId.DETAIL])
    }

    @Test
    fun orderQuickActionsRestoresOrderEvenIfCallerShuffled() {
        val shuffled = five().reversed()
        assertEquals(five().map { it.id }, orderQuickActions(shuffled).map { it.id })
    }

    @Test
    fun disabledActionStaysInTheList() {
        val actions = buildQuickActions(
            favoriteLabel = "收藏",
            downloadLabel = "下载",
            shareLabel = "分享",
            switchSourceLabel = "换源",
            detailLabel = "详情",
            downloadEnabled = false,
            switchSourceEnabled = false,
        )
        // 置灰 ≠ 消失：五个位置一个都不能少
        assertEquals(5, actions.size)
        assertFalse(actions.first { it.id == QuickActionId.DOWNLOAD }.enabled)
        assertFalse(actions.first { it.id == QuickActionId.SWITCH_SOURCE }.enabled)
        assertTrue(actions.first { it.id == QuickActionId.FAVORITE }.enabled)
    }

    @Test
    fun onlyFavoriteCarriesSelectedState() {
        val actions = buildQuickActions(
            favoriteLabel = "收藏",
            downloadLabel = "下载",
            shareLabel = "分享",
            switchSourceLabel = "换源",
            detailLabel = "详情",
            favoriteSelected = true,
        )
        assertTrue(actions.first { it.id == QuickActionId.FAVORITE }.selected)
        assertFalse(actions.filter { it.id != QuickActionId.FAVORITE }.any { it.selected })
    }

    @Test
    fun favoriteIconFollowsSelectedState() {
        val off = QuickAction.Favorite(label = "收藏", selected = false)
        val on = QuickAction.Favorite(label = "收藏", selected = true)
        // 实心心 = 已收藏，空心 = 未收藏；两个图标不能画反
        assertFalse(off.icon == on.icon)
    }
}
