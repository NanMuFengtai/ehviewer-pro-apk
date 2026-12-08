package com.ehviewer.core.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class TwoPagePagerTest {
    @Test
    fun emptyGalleryHasNoScreens() {
        val pager = TwoPagePager(pageCount = 0)
        assertEquals(0, pager.screenCount)
        assertEquals(emptyList<Int>(), pager.pagesAt(0))
        assertEquals(0, pager.pageToScreen(0))
    }

    @Test
    fun singlePageCoverAlone() {
        val pager = TwoPagePager(pageCount = 1)
        assertEquals(1, pager.screenCount)
        assertEquals(listOf(0), pager.pagesAt(0))
        assertEquals(0, pager.pageToScreen(0))
    }

    @Test
    fun twoPagesCoverAlone() {
        val pager = TwoPagePager(pageCount = 2)
        assertEquals(2, pager.screenCount)
        assertEquals(listOf(0), pager.pagesAt(0))
        assertEquals(listOf(1), pager.pagesAt(1))
        assertEquals(1, pager.pageToScreen(1))
    }

    @Test
    fun threePagesCoverAlone() {
        val pager = TwoPagePager(pageCount = 3)
        assertEquals(2, pager.screenCount)
        assertEquals(listOf(0), pager.pagesAt(0))
        assertEquals(listOf(1, 2), pager.pagesAt(1))
        assertEquals(1, pager.pageToScreen(1))
        assertEquals(1, pager.pageToScreen(2))
    }

    @Test
    fun eighteenPagesCoverAlone() {
        val pager = TwoPagePager(pageCount = 18)
        assertEquals(10, pager.screenCount)
        assertEquals(listOf(0), pager.pagesAt(0))
        assertEquals(listOf(1, 2), pager.pagesAt(1))
        assertEquals(listOf(3, 4), pager.pagesAt(2))
        assertEquals(listOf(17), pager.pagesAt(9))
        assertEquals(9, pager.pageToScreen(17))
    }

    @Test
    fun eighteenPagesNoCoverAlone() {
        val pager = TwoPagePager(pageCount = 18, coverAlone = false)
        assertEquals(9, pager.screenCount)
        assertEquals(listOf(0, 1), pager.pagesAt(0))
        assertEquals(listOf(16, 17), pager.pagesAt(8))
        assertEquals(0, pager.pageToScreen(1))
        assertEquals(8, pager.pageToScreen(16))
    }

    @Test
    fun nineteenPagesNoCoverAloneTailIsSingle() {
        val pager = TwoPagePager(pageCount = 19, coverAlone = false)
        assertEquals(10, pager.screenCount)
        assertEquals(listOf(18), pager.pagesAt(9))
        assertEquals(9, pager.pageToScreen(18))
    }

    @Test
    fun reversedSwapsOrderWithinScreen() {
        val ltr = TwoPagePager(pageCount = 18, reversed = false)
        val rtl = TwoPagePager(pageCount = 18, reversed = true)
        assertEquals(listOf(1, 2), ltr.pagesAt(1))
        assertEquals(listOf(2, 1), rtl.pagesAt(1))
        // 封面和末屏只有一页，反转不影响
        assertEquals(listOf(0), rtl.pagesAt(0))
        assertEquals(listOf(17), rtl.pagesAt(9))
        // 分屏本身不受反转影响
        assertEquals(ltr.screenCount, rtl.screenCount)
        assertEquals(ltr.pageToScreen(7), rtl.pageToScreen(7))
    }

    @Test
    fun pageToScreenRoundTrip() {
        listOf(true, false).forEach { coverAlone ->
            listOf(false, true).forEach { reversed ->
                val pager = TwoPagePager(pageCount = 37, coverAlone = coverAlone, reversed = reversed)
                (0 until 37).forEach { page ->
                    val screen = pager.pageToScreen(page)
                    assertTrue(
                        page in pager.pagesAt(screen),
                        "page $page (coverAlone=$coverAlone, reversed=$reversed) 应落在 $screen 屏",
                    )
                }
            }
        }
    }

    @Test
    fun everyScreenCoveredExactlyOnce() {
        listOf(true, false).forEach { coverAlone ->
            val pageCount = 37
            val pager = TwoPagePager(pageCount = pageCount, coverAlone = coverAlone)
            val seen = mutableListOf<Int>()
            (0 until pager.screenCount).forEach { screen -> seen += pager.pagesAt(screen) }
            assertEquals((0 until pageCount).toList(), seen.sorted())
            assertEquals(pageCount, seen.size)
            assertEquals(pageCount, seen.distinct().size)
        }
    }

    @Test
    fun outOfRangeScreensAreEmpty() {
        val pager = TwoPagePager(pageCount = 18)
        assertEquals(emptyList<Int>(), pager.pagesAt(-1))
        assertEquals(emptyList<Int>(), pager.pagesAt(10))
    }

    @Test
    fun pageToScreenClampsOutOfRange() {
        val pager = TwoPagePager(pageCount = 18)
        assertEquals(0, pager.pageToScreen(-5))
        assertEquals(9, pager.pageToScreen(999))
    }

    @Test
    fun screenToFirstPageUsesReadingOrder() {
        val rtl = TwoPagePager(pageCount = 18, reversed = true)
        // 反向阅读时 pagesAt(1) = [2, 1]，进度仍取逻辑上靠前的第 1 页（0-based 的 1）
        assertEquals(1, rtl.screenToFirstPage(1))
        assertEquals(0, rtl.screenToFirstPage(0))
        val empty = TwoPagePager(pageCount = 0)
        assertEquals(0, empty.screenToFirstPage(0))
    }

    @Test
    fun progressRestoresOnTheSameScreen() {
        // 从历史恢复：startPage（逻辑页）先换算成屏，恢复后该页必须还在这一屏里
        listOf(true, false).forEach { coverAlone ->
            listOf(false, true).forEach { reversed ->
                val pager = TwoPagePager(pageCount = 18, coverAlone = coverAlone, reversed = reversed)
                (0 until 18).forEach { page ->
                    val screen = pager.pageToScreen(page)
                    assertTrue(
                        page in pager.pagesAt(screen),
                        "恢复第 $page 页后应落在包含它的屏 $screen（coverAlone=$coverAlone, reversed=$reversed）",
                    )
                    // 落库取这一屏逻辑序最靠前的页，反向阅读也不会记到后面那页
                    assertEquals(
                        pager.pagesAt(screen).min(),
                        pager.screenToFirstPage(screen),
                    )
                }
            }
        }
    }

    @Test
    fun rtlKeepsProgressAtFirstReadPage() {
        val rtl = TwoPagePager(pageCount = 18, reversed = true)
        // 反向阅读屏 1 = [2, 1]（先读的 1 在右），进度应记 1 而不是 2
        assertEquals(1, rtl.screenToFirstPage(1))
        assertEquals(1, rtl.pageToScreen(1))
        assertEquals(1, rtl.pageToScreen(2))
    }
}

/**
 * 封面独占开/关（iOS 这轮把写死的 `coverAlone = true` 换成了设置项，判据和 Android 同一份）。
 *
 * 一组 6 页的实测夹具正好覆盖「屏数 / 首屏页数 / 末屏边界」三件事。
 */
class TwoPageCoverAloneTest {
    @Test
    fun sixPagesCoverAlonePutsTheCoverAlone() {
        val pager = TwoPagePager(pageCount = 6, coverAlone = true)
        assertEquals(4, pager.screenCount)
        assertEquals(listOf(0), pager.pagesAt(0))
        assertEquals(listOf(1, 2), pager.pagesAt(1))
        assertEquals(listOf(5), pager.pagesAt(3))
        // 末屏的页码：章节浮层判「是否到末屏」靠它，不能按页数算
        assertEquals(3, pager.screenCount - 1)
        assertEquals(5, pager.screenToFirstPage(pager.screenCount - 1))
    }

    @Test
    fun sixPagesNoCoverAloneStartsWithTwoPages() {
        val pager = TwoPagePager(pageCount = 6, coverAlone = false)
        assertEquals(3, pager.screenCount)
        assertEquals(listOf(0, 1), pager.pagesAt(0))
        assertEquals(listOf(4, 5), pager.pagesAt(2))
        assertEquals(2, pager.screenCount - 1)
        assertEquals(4, pager.screenToFirstPage(pager.screenCount - 1))
    }

    @Test
    fun switchingCoverAloneMovesThePageToAnotherScreen() {
        // 切开关时同一页会换屏号：阅读器要按新表滚回去，不能停在原地（否则会跳到别的页）
        val on = TwoPagePager(pageCount = 6, coverAlone = true)
        val off = TwoPagePager(pageCount = 6, coverAlone = false)
        assertEquals(1, on.pageToScreen(1))
        assertEquals(0, off.pageToScreen(1))
        assertEquals(2, on.pageToScreen(3))
        assertEquals(1, off.pageToScreen(3))
        // 封面那一页两种配置都在第 0 屏
        assertEquals(0, on.pageToScreen(0))
        assertEquals(0, off.pageToScreen(0))
    }

    @Test
    fun zoomOwnerFollowsCoverAlone() {
        val on = TwoPagePager(pageCount = 6, coverAlone = true)
        val off = TwoPagePager(pageCount = 6, coverAlone = false)
        // 开着：第 1、2 页同屏，共用一份缩放
        assertEquals(zoomOwnerOf(on, 1), zoomOwnerOf(on, 2))
        // 关着：第 1、2 页分属两屏，各缩各的
        assertNotEquals(zoomOwnerOf(off, 1), zoomOwnerOf(off, 2))
        assertEquals(listOf(0, 1), zoomOwnerOf(off, 0).pages)
        assertEquals(2, zoomOwnerOf(off, 0).pagesPerScreen)
        assertEquals(1, zoomOwnerOf(on, 0).pagesPerScreen)
    }

    @Test
    fun singlePageModeIgnoresCoverAlone() {
        // 单页/条漫不走双页：一页一屏，这个开关根本不该被读到
        assertEquals(listOf(3), zoomOwnerOf(null, 3).pages)
        assertEquals(1, zoomOwnerOf(null, 3).pagesPerScreen)
    }
}

/**
 * 起始页落在哪一屏：阅读进度恢复（E 站 Room、picacg 分话历史）就靠这条。
 *
 * 起始页 1 / 2 / 7 / 8 / 末页，coverAlone 开/关、双页反向都要能落回「包含这一页的那一屏」，
 * 而且 screenToFirstPage 要等于这一屏里最小的页号，页码才不会跳。
 */
class TwoPagePagerStartPageTest {
    private val startPages = listOf(0, 1, 2, 6, 7, 8, 11)

    @Test
    fun everyStartPageLandsOnItsScreen() {
        for (coverAlone in listOf(true, false)) {
            val pager = TwoPagePager(pageCount = 12, coverAlone = coverAlone)
            for (start in startPages) {
                val screen = pager.pageToScreen(start)
                assertTrue(screen in 0 until pager.screenCount, "screen $screen out of range")
                assertTrue(
                    start in pager.pagesAt(screen),
                    "page $start not on screen $screen (coverAlone=$coverAlone)",
                )
                assertEquals(
                    pager.pagesAt(screen).min(),
                    pager.screenToFirstPage(screen),
                    "first page of screen $screen (coverAlone=$coverAlone)",
                )
            }
        }
    }

    @Test
    fun lastPageOfThirteenLandsOnLastScreen() {
        val pager = TwoPagePager(pageCount = 13, coverAlone = true)
        assertEquals(6, pager.pageToScreen(12))
        assertEquals(listOf(11, 12), pager.pagesAt(6))
        assertEquals(11, pager.screenToFirstPage(6))
    }

    @Test
    fun reversedDoesNotChangeWhichScreenAPageIsOn() {
        val ltr = TwoPagePager(pageCount = 12, coverAlone = true, reversed = false)
        val rtl = TwoPagePager(pageCount = 12, coverAlone = true, reversed = true)
        for (page in 0 until 12) {
            assertEquals(ltr.pageToScreen(page), rtl.pageToScreen(page), "page $page")
        }
        // 屏内顺序反了，但「这一屏的第一页」还是靠前的那页，进度不能跟着反
        assertEquals(7, ltr.screenToFirstPage(4))
        assertEquals(7, rtl.screenToFirstPage(4))
    }

    @Test
    fun outOfRangeScreenClampsInsteadOfJumpingToFirstPage() {
        val pager = TwoPagePager(pageCount = 12, coverAlone = true)
        // 7 屏：超出范围的索引收敛到最近一屏，而不是「回第 1 页」
        assertEquals(11, pager.screenToFirstPage(99))
        assertEquals(0, pager.screenToFirstPage(-5))
        assertEquals(7, pager.screenToFirstPage(4))
    }
}
