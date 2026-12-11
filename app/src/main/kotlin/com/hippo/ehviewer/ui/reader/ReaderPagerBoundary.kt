package com.hippo.ehviewer.ui.reader

import com.ehviewer.core.reader.TwoPagePager

/**
 * 阅读器 pager 的最后一格下标，用于判断「翻到头了」。
 *
 * pager 的单位在双页模式下是「屏」（[TwoPagePager.screenCount]），其它模式是逻辑页。
 * 拿逻辑页数去比双页的 `currentPage`，最后一屏永远判不到边界——3 页开 coverAlone 只有 2 屏，
 * `currentPage` 最大是 1，而 `pageLoader.size - 1` 是 2，于是「下一话」浮层永远不出现。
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

/**
 * 章节浮层的贴边规则在 `core/common` 的 `com.ehviewer.core.reader.chapterHintSide`，
 * 这里只把结果转成 Compose 的对齐方式——两端（Android 竖条、iOS 底栏/浮层）共用一套判据，
 * 不要再各自写一份方向判断（2026-12-07 就是两份实现里 Android 那份写死了左/右）。
 */
internal fun chapterHintAlignment(isPrevious: Boolean, isRtl: Boolean): androidx.compose.ui.Alignment = when (com.ehviewer.core.reader.chapterHintSide(isPrevious, isRtl)) {
    com.ehviewer.core.reader.ChapterHintSide.START -> androidx.compose.ui.Alignment.CenterStart
    com.ehviewer.core.reader.ChapterHintSide.END -> androidx.compose.ui.Alignment.CenterEnd
}

/** 一话的第一屏包含哪些逻辑页：单页 `[0]`；双页不封面独占时是 `[0, 1]`。 */
internal fun firstScreenPageIndexes(twoPage: TwoPagePager?): List<Int> = twoPage?.pagesAt(0) ?: listOf(0)
