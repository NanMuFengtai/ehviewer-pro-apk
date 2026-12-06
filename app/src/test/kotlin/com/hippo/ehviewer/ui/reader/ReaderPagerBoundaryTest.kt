package com.hippo.ehviewer.ui.reader

import com.ehviewer.core.reader.TwoPagePager
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「翻到头」的边界：双页按屏、单页按页。
 *
 * 钉住 [ReaderScreen] 里那个老 bug——3 页 + coverAlone 在双页下只有 2 屏，
 * 用 `pageLoader.size - 1` 判边界永远为 false，「下一話」浮层出不来。
 */
class ReaderPagerBoundaryTest {
    @Test
    fun twoPageWithCoverAloneCountsScreensNotPages() {
        val pager = TwoPagePager(pageCount = 3, coverAlone = true)
        assertEquals(2, pager.screenCount)
        // 最后一屏放的是第 2、3 页，下标 1；不是 pageCount - 1 = 2
        assertEquals(1, lastPagerIndex(pager, pageCount = 3))
    }

    @Test
    fun twoPageWithoutCoverAloneCountsScreens() {
        val pager = TwoPagePager(pageCount = 4, coverAlone = false)
        assertEquals(2, pager.screenCount)
        assertEquals(1, lastPagerIndex(pager, pageCount = 4))
    }

    @Test
    fun twoPageOddPageCountLeavesLastScreenSingle() {
        val pager = TwoPagePager(pageCount = 5, coverAlone = true)
        assertEquals(3, pager.screenCount) // 0:[0] 1:[1,2] 2:[3,4]
        assertEquals(2, lastPagerIndex(pager, pageCount = 5))
    }

    @Test
    fun singlePageUsesPageCount() {
        assertEquals(2, lastPagerIndex(twoPage = null, pageCount = 3))
        assertEquals(20, lastPagerIndex(twoPage = null, pageCount = 21))
    }

    @Test
    fun emptyBookHasNoLastSlot() {
        assertEquals(-1, lastPagerIndex(twoPage = null, pageCount = 0))
        assertEquals(-1, lastPagerIndex(TwoPagePager(pageCount = 0), pageCount = 0))
    }
}
