package com.hippo.ehviewer.ui.reader

import com.ehviewer.core.reader.TwoPagePager
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 进度换算：「当前显示位置」↔「落库页号」。
 *
 * 这层以前散在 `SliderPagerDoubleSync` 的两个 lambda 和阅读器初始页里，
 * 双页那次屏/页混淆（显示 2/12、实际第 1 页）就是没单测钉住。
 */
class ReaderProgressTest {
    @Test
    fun singlePageIsIdentity() {
        assertEquals(0, progressPageOf(0, twoPage = null))
        assertEquals(4, progressPageOf(4, twoPage = null))
        assertEquals(4, displayIndexOf(4, twoPage = null))
    }

    @Test
    fun twoPageStoresFirstPageOfScreen() {
        // 3 页 + 封面独占 = 2 屏：0:[0]、1:[1,2]
        val pager = TwoPagePager(pageCount = 3, coverAlone = true)
        assertEquals(0, progressPageOf(0, pager))
        assertEquals(1, progressPageOf(1, pager))
        assertEquals(1, displayIndexOf(1, pager))
    }

    @Test
    fun twoPageWithoutCoverAloneSplitsFromPageZero() {
        // 4 页 = 2 屏：0:[0,1]、1:[2,3]
        val pager = TwoPagePager(pageCount = 4, coverAlone = false)
        assertEquals(0, progressPageOf(0, pager))
        assertEquals(2, progressPageOf(1, pager))
        assertEquals(1, displayIndexOf(2, pager))
    }

    @Test
    fun roundTripLandsOnSameScreen() {
        // 「退出存了哪一页 → 再进去落在哪一屏」必须是同一屏，否则续读会跳屏
        listOf(
            TwoPagePager(pageCount = 3, coverAlone = true),
            TwoPagePager(pageCount = 18, coverAlone = true),
            TwoPagePager(pageCount = 18, coverAlone = true, reversed = true),
            TwoPagePager(pageCount = 18, coverAlone = false),
            TwoPagePager(pageCount = 7, coverAlone = false, reversed = true),
        ).forEach { pager ->
            repeat(pager.screenCount) { screen ->
                val stored = progressPageOf(screen, pager)
                assertEquals(
                    "pager=$pager screen=$screen stored=$stored",
                    screen,
                    displayIndexOf(stored, pager),
                )
            }
        }
    }

    @Test
    fun outOfRangeProgressClampsInsteadOfJumpingToFirstPage() {
        // 旧历史可能存着比当前页数还大的页码；收敛到末屏，而不是跳回第 1 页
        val pager = TwoPagePager(pageCount = 3, coverAlone = true)
        assertEquals(1, displayIndexOf(99, pager))
    }
}
