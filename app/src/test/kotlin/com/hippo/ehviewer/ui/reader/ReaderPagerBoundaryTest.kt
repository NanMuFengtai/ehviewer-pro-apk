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

    // ---- 章节浮层贴边（别抢有效的翻页点按）----

    @Test
    fun chapterHintSitsOnDeadSideOnly() {
        // LTR：左缘 = 上一页，所以「上一話」贴左；右缘 = 下一页，「下一話」贴右
        assertEquals(ChapterHintSide.START, chapterHintSide(isPrevious = true, isRtl = false))
        assertEquals(ChapterHintSide.END, chapterHintSide(isPrevious = false, isRtl = false))
        // RTL：左右反过来（左缘 = 下一页、右缘 = 上一页）
        assertEquals(ChapterHintSide.END, chapterHintSide(isPrevious = true, isRtl = true))
        assertEquals(ChapterHintSide.START, chapterHintSide(isPrevious = false, isRtl = true))
    }

    // ---- 读完自动进下一话 ----

    @Test
    fun autoAdvanceIsOffByDefault() {
        val pager = TwoPagePager(pageCount = 3, coverAlone = true)
        assertEquals(
            false,
            shouldAutoAdvanceChapter(
                enabled = false,
                webtoon = false,
                hasNextChapter = true,
                currentPage = 1,
                pageCount = 3,
                twoPage = pager,
            ),
        )
    }

    @Test
    fun autoAdvanceFiresOnLastScreenNotLastPage() {
        val pager = TwoPagePager(pageCount = 3, coverAlone = true)
        // 3 页只有 2 屏：停在屏 1 = 末屏，这时该跳；屏 0 不该跳
        assertEquals(
            true,
            shouldAutoAdvanceChapter(
                enabled = true,
                webtoon = false,
                hasNextChapter = true,
                currentPage = 1,
                pageCount = 3,
                twoPage = pager,
            ),
        )
        assertEquals(
            false,
            shouldAutoAdvanceChapter(
                enabled = true,
                webtoon = false,
                hasNextChapter = true,
                currentPage = 0,
                pageCount = 3,
                twoPage = pager,
            ),
        )
    }

    @Test
    fun autoAdvanceSinglePageUsesPageIndex() {
        assertEquals(
            true,
            shouldAutoAdvanceChapter(
                enabled = true,
                webtoon = false,
                hasNextChapter = true,
                currentPage = 2,
                pageCount = 3,
                twoPage = null,
            ),
        )
        assertEquals(
            false,
            shouldAutoAdvanceChapter(
                enabled = true,
                webtoon = false,
                hasNextChapter = true,
                currentPage = 1,
                pageCount = 3,
                twoPage = null,
            ),
        )
    }

    @Test
    fun autoAdvanceStopsOnLastChapterAndWebtoon() {
        val pager = TwoPagePager(pageCount = 3, coverAlone = true)
        assertEquals(
            false,
            shouldAutoAdvanceChapter(
                enabled = true,
                webtoon = false,
                hasNextChapter = false, // 最后一话：停住
                currentPage = 1,
                pageCount = 3,
                twoPage = pager,
            ),
        )
        assertEquals(
            false,
            shouldAutoAdvanceChapter(
                enabled = true,
                webtoon = true, // 条漫不参与
                hasNextChapter = true,
                currentPage = 3,
                pageCount = 4,
                twoPage = null,
            ),
        )
    }

    @Test
    fun autoAdvanceEmptyBookDoesNotFire() {
        assertEquals(
            false,
            shouldAutoAdvanceChapter(
                enabled = true,
                webtoon = false,
                hasNextChapter = true,
                currentPage = 0,
                pageCount = 0,
                twoPage = null,
            ),
        )
    }

    @Test
    fun emptyBookHasNoLastSlot() {
        assertEquals(-1, lastPagerIndex(twoPage = null, pageCount = 0))
        assertEquals(-1, lastPagerIndex(TwoPagePager(pageCount = 0), pageCount = 0))
    }
}
