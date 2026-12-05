package com.hippo.ehviewer.ui.reader

import androidx.compose.ui.geometry.Offset
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion
import eu.kanade.tachiyomi.ui.reader.viewer.getAction
import eu.kanade.tachiyomi.ui.reader.viewer.navigation.DisabledNavigation
import eu.kanade.tachiyomi.ui.reader.viewer.navigation.RightAndLeftNavigation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 阅读器方向语义的回归测试。
 *
 * 背景：hitomi 在模拟器上「第 1 页左右滑、点右缘不翻页」。根因不是取图，
 * 而是默认阅读方向是从右往左：第 1 页上点右缘/向左滑都是「上一页」。
 * 这几条把方向语义钉死，以后再改手势不会又把它当成 bug 查一遍。
 */
class ReaderTurnDirectionTest {

    @Test
    fun defaultPreferenceIsRightToLeft() {
        assertEquals(ReadingModeType.RIGHT_TO_LEFT, resolveReadingMode(0, webtoon = false))
    }

    @Test
    fun defaultPreferenceWithWebtoonTagIsWebtoon() {
        assertEquals(ReadingModeType.WEBTOON, resolveReadingMode(0, webtoon = true))
    }

    @Test
    fun explicitPreferenceWins() {
        assertEquals(ReadingModeType.LEFT_TO_RIGHT, resolveReadingMode(ReadingModeType.LEFT_TO_RIGHT.prefValue, false))
        assertEquals(ReadingModeType.VERTICAL, resolveReadingMode(ReadingModeType.VERTICAL.prefValue, true))
    }

    @Test
    fun rightAndLeftNavigationPutsLeftAndRightThirdsOnEdges() {
        val regions = RightAndLeftNavigation.regions()
        assertEquals(NavigationRegion.LEFT, regions.getAction(Offset(0.05f, 0.5f)))
        assertEquals(NavigationRegion.MENU, regions.getAction(Offset(0.5f, 0.5f)))
        assertEquals(NavigationRegion.RIGHT, regions.getAction(Offset(0.95f, 0.5f)))
    }

    @Test
    fun rtlRightEdgeMeansPreviousAndLeftEdgeMeansNext() {
        // 默认 RTL：第 1 页点右缘 = 上一页 → 没有上一页，看起来就是「没反应」
        assertEquals(PageTurnDirection.PREVIOUS, NavigationRegion.RIGHT.pageTurn(isRtl = true))
        assertEquals(PageTurnDirection.NEXT, NavigationRegion.LEFT.pageTurn(isRtl = true))
    }

    @Test
    fun ltrRightEdgeMeansNext() {
        assertEquals(PageTurnDirection.NEXT, NavigationRegion.RIGHT.pageTurn(isRtl = false))
        assertEquals(PageTurnDirection.PREVIOUS, NavigationRegion.LEFT.pageTurn(isRtl = false))
    }

    @Test
    fun semanticRegionsDoNotFlipWithRtl() {
        assertEquals(PageTurnDirection.NEXT, NavigationRegion.NEXT.pageTurn(isRtl = true))
        assertEquals(PageTurnDirection.PREVIOUS, NavigationRegion.PREV.pageTurn(isRtl = true))
        assertEquals(PageTurnDirection.NEXT, NavigationRegion.NEXT.pageTurn(isRtl = false))
    }

    @Test
    fun menuRegionDoesNotTurnPage() {
        assertNull(NavigationRegion.MENU.pageTurn(isRtl = true))
    }

    @Test
    fun disabledNavigationFallsBackToMenu() {
        // 没有任何区域时 getAction 兜底成 MENU，点哪儿都只开菜单
        assertEquals(NavigationRegion.MENU, DisabledNavigation.regions().getAction(Offset(0.9f, 0.5f)))
    }
}
