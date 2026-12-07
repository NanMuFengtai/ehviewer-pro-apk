package com.hippo.ehviewer.ui.reader

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.ehviewer.core.reader.TwoPagePager
import com.hippo.ehviewer.gallery.PageLoader
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull

/**
 * 滑块 / 页码 / pager 三者同步。
 *
 * 单页模式下 pager 的单位就是逻辑页；双页模式下 pager 的单位是「屏」，
 * 所以通过 [TwoPagePager] 把屏号换算成逻辑页（反之亦然），
 * 对外仍然只暴露逻辑页（[sliderValue]、[PageLoader.startPage]），进度存储不用改。
 *
 * 两个方向都常驻：翻屏/滚动 → 滑块；拖动滑块 → 跳 pager。
 * 用 [dragging] 而不是「组合时判断一次」来避免两个方向互相打架
 * （拖动期间忽略 pager 回推，松手后恢复跟随）。
 */
@Stable
class SliderPagerDoubleSync(
    private val lazyListState: LazyListState,
    private val pagerState: PagerState,
    private val pageLoader: PageLoader,
) {
    /** 用户正在拖滑块：这段时间 pager 的变化不回推滑块，避免和拖动打架。 */
    private var dragging by mutableStateOf(false)

    var sliderValue by mutableIntStateOf(pageLoader.startPage + 1)
        private set

    fun sliderScrollTo(index: Int) {
        dragging = true
        sliderValue = index.coerceIn(1, pageLoader.size)
    }

    fun reset() {
        dragging = false
    }

    @Composable
    fun Sync(webtoon: Boolean, twoPage: TwoPagePager?, onPageSelected: () -> Unit) {
        // 屏号 ↔ 页号只有这一条换算（progressPageOf / displayIndexOf），别再各写一份
        val pageOf = remember(twoPage) { { screen: Int -> progressPageOf(screen, twoPage) } }
        val screenOf = remember(twoPage) { { page: Int -> displayIndexOf(page, twoPage) } }
        val currentOnPageSelected by rememberUpdatedState(onPageSelected)

        // pager / 列表 → 滑块
        val followFlow = remember(webtoon, pageOf) {
            if (webtoon) {
                snapshotFlow {
                    with(lazyListState.layoutInfo) {
                        visibleItemsInfo.lastOrNull {
                            it.offset <= maxOf(viewportStartOffset, viewportEndOffset - it.size)
                        }?.index
                    }
                }.filterNotNull()
            } else {
                snapshotFlow { pageOf(pagerState.currentPage) }
            }
        }
        LaunchedEffect(followFlow) {
            followFlow.collect { page ->
                if (dragging) return@collect
                if (sliderValue != page + 1) sliderValue = page + 1
                pageLoader.startPage = page
                currentOnPageSelected()
            }
        }

        // 滑块 → pager / 列表（只在拖动期间生效）
        LaunchedEffect(webtoon, screenOf, dragging) {
            if (!dragging) return@LaunchedEffect
            snapshotFlow { sliderValue - 1 }.collectLatest { page ->
                if (webtoon) {
                    lazyListState.scrollToItem(page)
                } else {
                    pagerState.animateScrollToPage(screenOf(page))
                }
                pageLoader.startPage = page
            }
        }
    }
}

@Stable
@Composable
fun rememberSliderPagerDoubleSyncState(
    lazyListState: LazyListState,
    pagerState: PagerState,
    pageLoader: PageLoader,
): SliderPagerDoubleSync = remember {
    SliderPagerDoubleSync(lazyListState, pagerState, pageLoader)
}
