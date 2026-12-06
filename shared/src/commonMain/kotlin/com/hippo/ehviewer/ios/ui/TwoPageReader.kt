package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import com.ehviewer.core.reader.TwoPagePager

/**
 * 双页视图：pager 的单位是「屏」，一屏放 1–2 页。
 *
 * 分屏规则全部来自 core 的 [TwoPagePager]（和 Android 共用一份）：
 * 封面单独一屏、之后每屏两页、末屏单张。这里只负责摆位置，不重新算页。
 *
 * 一屏只有一页时（封面、奇数末屏）那页居中占满整屏宽度；
 * 两页时各占一半、各自 Fit 居中（和 Android 当前实现一致，贴中线的视觉以后再统一）。
 */
@Composable
fun TwoPagePagerView(
    pagerState: PagerState,
    pages: List<PageRef>,
    pager: TwoPagePager,
    reversed: Boolean,
    modifier: Modifier = Modifier,
) {
    HorizontalPager(
        state = pagerState,
        // 反向阅读时整个 pager 从右往左翻
        reverseLayout = reversed,
        modifier = modifier.fillMaxSize(),
    ) { screen ->
        val indices = pager.pagesAt(screen)
        // pagesAt 按「阅读顺序」给出（先读的在前）；屏幕上要按视觉左右摆：
        // 正常模式先读的在左，反向模式先读的在右 —— 所以反向时把视觉顺序倒过来
        val visual = if (reversed) indices.reversed() else indices
        Row(modifier = Modifier.fillMaxSize().background(Color(0xFF111111))) {
            visual.forEach { index ->
                Box(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                ) {
                    ReaderPageView(
                        page = pages[index],
                        index = index,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                }
            }
        }
    }
}
