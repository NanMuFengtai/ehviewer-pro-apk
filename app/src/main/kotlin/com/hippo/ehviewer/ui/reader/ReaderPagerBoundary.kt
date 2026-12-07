package com.hippo.ehviewer.ui.reader

import com.ehviewer.core.reader.TwoPagePager

/**
 * 阅读器 pager 的最后一格下标，用于判断「翻到头了」。
 *
 * pager 的单位在双页模式下是「屏」（[TwoPagePager.screenCount]），其它模式是逻辑页。
 * 拿逻辑页数去比双页的 `currentPage`，最后一屏永远判不到边界——3 页开 coverAlone 只有 2 屏，
 * `currentPage` 最大是 1，而 `pageLoader.size - 1` 是 2，于是「下一話」浮层永远不出现。
 */
internal fun lastPagerIndex(twoPage: TwoPagePager?, pageCount: Int): Int = (twoPage?.screenCount ?: pageCount) - 1

/**
 * 是否该自动进下一话。
 *
 * 判据只有「pager 停在最后一格」一条，双页仍是屏（[lastPagerIndex]）。
 * 关着、条漫、没有下一话、或者还没到末格都不跳——最后一话停在末屏，等用户自己退。
 */
internal fun shouldAutoAdvanceChapter(
    enabled: Boolean,
    webtoon: Boolean,
    hasNextChapter: Boolean,
    currentPage: Int,
    pageCount: Int,
    twoPage: TwoPagePager?,
): Boolean = enabled && !webtoon && hasNextChapter && currentPage == lastPagerIndex(twoPage, pageCount)

/** 章节浮层贴哪一边。 */
internal enum class ChapterHintSide { START, END }

/**
 * 「上一話 / 下一話」浮层贴哪条边。
 *
 * 浮层要贴在**翻页本来就没反应**的那条边上，否则会把该方向的点按翻页抢走：
 * RTL（从右往左）里左缘 = 下一页、右缘 = 上一页。所以
 * - 「上一話」：LTR 贴左缘（首屏时往左翻是上一页，本来就没页）、RTL 贴右缘；
 * - 「下一話」：LTR 贴右缘（末屏往前翻没页）、RTL 贴左缘。
 *
 * 以前不管阅读方向都写死「上一話在左、下一話在右」，RTL 下正好压住有效方向
 * （2026-12-07 手势矩阵回归时发现：RTL 首屏点左缘想翻下一页，结果跳回了上一话）。
 */
internal fun chapterHintSide(isPrevious: Boolean, isRtl: Boolean): ChapterHintSide = if (isPrevious xor isRtl) ChapterHintSide.START else ChapterHintSide.END
