package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import com.ehviewer.core.reader.PageZoom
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
    /**
     * 缩放态（按**屏**共享一份，见 core 的 `zoomOwnerOf`）。
     *
     * 一屏两张图必须作为一个整体缩放/平移，各缩各的会出现「撕裂」：两张图的边界对不上。
     */
    zoom: MutableState<PageZoom>,
    modifier: Modifier = Modifier,
) {
    HorizontalPager(
        state = pagerState,
        // 反向阅读时整个 pager 从右往左翻
        reverseLayout = reversed,
        modifier = modifier.fillMaxSize(),
        // 缩放态下单指拖动是平移，pager 自己不许翻屏
        userScrollEnabled = !zoom.value.zoomed,
    ) { screen ->
        // pagesAt 已经按「阅读顺序」给出（反向时先读的页在前，即较后的逻辑页在前），
        // 直接按这个顺序从左往右摆就是对的：正常模式先读的在左，反向模式先读的在右。
        // 不要再反转一次——那会正好把它抵消掉（这个坑踩过一轮，靠 LTR/RTL 两张截图对比发现的）。
        val indices = pager.pagesAt(screen)
        val current = screen == pagerState.currentPage
        val z = if (current) zoom.value else PageZoom.NONE
        Row(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = z.scale
                    scaleY = z.scale
                    translationX = z.offsetX
                    translationY = z.offsetY
                }
                .then(if (current) Modifier.pageZoomGestures(zoom) else Modifier)
                .background(Color(0xFF111111)),
        ) {
            indices.forEach { index ->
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
