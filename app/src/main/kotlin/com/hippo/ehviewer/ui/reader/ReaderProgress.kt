package com.hippo.ehviewer.ui.reader

import com.ehviewer.core.reader.TwoPagePager

/**
 * 进度换算的唯一入口：**显示位置 ↔ 落库页号**。
 *
 * 阅读器里「当前在第几格」的单位随模式变——单页是页号、双页是屏号、条漫是最后可见项的下标；
 * 落库和详情页「读到 N 页」用的永远是**逻辑页号（0 基）**。这层换算以前散在
 * `SliderPagerDoubleSync` 的两个 lambda 和 `ReaderScreen` 的初始页里，屏/页混淆过一次
 * （双页 2/12 那个老 bug），所以抽出来给单测钉住。
 *
 * 双页取的是**这一屏里逻辑顺序最前的那一页**（[TwoPagePager.screenToFirstPage]）：
 * 一屏两页时存第 2 页而不是第 3 页，用户续读回来落回的正是同一屏，不会跳过没看完的那页。
 */
internal fun progressPageOf(displayIndex: Int, twoPage: TwoPagePager?): Int = twoPage?.screenToFirstPage(displayIndex) ?: displayIndex

/**
 * [progressPageOf] 的反向：落库的页号 → 重进阅读器时 pager 的初始下标。
 *
 * 必须和 [progressPageOf] 成对使用，且满足 `displayIndexOf(progressPageOf(screen)) == screen`，
 * 否则「退出再进」会落到隔壁一屏。
 */
internal fun displayIndexOf(page: Int, twoPage: TwoPagePager?): Int = twoPage?.pageToScreen(page) ?: page
