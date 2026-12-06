package com.hippo.ehviewer.ui.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import arrow.core.partially1
import com.ehviewer.core.reader.TwoPagePager
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.gallery.Page
import com.hippo.ehviewer.gallery.PageLoader
import eu.kanade.tachiyomi.ui.reader.viewer.NavigationRegions
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion
import eu.kanade.tachiyomi.ui.reader.viewer.getAction
import kotlin.contracts.contract
import kotlinx.coroutines.launch
import me.saket.telephoto.zoomable.OverzoomEffect
import me.saket.telephoto.zoomable.Viewport
import me.saket.telephoto.zoomable.ZoomLimit
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.spatial.CoordinateSpace
import me.saket.telephoto.zoomable.zoomable

/**
 * 双页阅读：pager 的单位是「屏」，不是逻辑页。
 *
 * 一屏放一页还是两页由 [TwoPagePager] 决定（封面单独、末屏单张都在那层算好），
 * 这里只负责把这一屏的 1–2 个 [PagerItem] 并排画出来，并把点击/长按/缩放
 * 行为对齐现有的单页阅读器（[PagerViewer]）。
 *
 * 不碰 [PageLoader]：每页的 `request` 由 [PagerItem] 自己发，双页只是多要一页。
 */
@Composable
fun TwoPageViewer(
    pagerState: PagerState,
    pager: TwoPagePager,
    isRtl: Boolean,
    pageLoader: PageLoader,
    navigator: () -> NavigationRegions,
    onSelectPage: (Page) -> Unit,
    onMenuRegionClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = pageLoader.pages
    val isRtlLayout = LocalLayoutDirection.current == LayoutDirection.Rtl
    HorizontalPager(
        state = pagerState,
        modifier = modifier,
        beyondViewportPageCount = 1,
        reverseLayout = isRtl xor isRtlLayout,
        key = { it },
    ) { screen ->
        val pages = remember(pager, screen) { pager.pagesAt(screen) }
        TwoPageContainer(
            screenPages = pages.map { items[it] },
            pagerState = pagerState,
            pageLoader = pageLoader,
            isRtl = isRtl,
            navigator = navigator,
            onSelectPage = onSelectPage,
            onMenuRegionClick = onMenuRegionClick,
        )
    }
}

@Composable
private fun TwoPageContainer(
    screenPages: List<Page>,
    pagerState: PagerState,
    pageLoader: PageLoader,
    isRtl: Boolean,
    navigator: () -> NavigationRegions,
    onSelectPage: (Page) -> Unit,
    onMenuRegionClick: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val zoomableState = rememberZoomableState(zoomSpec = TwoPageZoomSpec)
    val currentRtl by rememberUpdatedState(isRtl)
    // 缩放的初始比例固定 Fit：两张图各自 Fit 进自己那半屏，缩放作用于整屏
    zoomableState.contentScale = ContentScale.Fit

    val onLongClick: (Offset) -> Unit = { offset ->
        if (screenPages.isNotEmpty()) {
            val width = pagerState.layoutInfo.viewportSize.width
            val pick = if (screenPages.size == 1) {
                0
            } else if (offset.x < width / 2f) {
                0
            } else {
                1
            }
            onSelectPage(screenPages[pick])
        }
    }

    val onTap: ZoomableState?.(Offset) -> Unit = { offset ->
        scope.launch {
            with(pagerState) {
                // 用 layoutInfo 现读：layoutSize 可能捕获旧值
                val size = layoutInfo.viewportSize.toSize()
                val (w, h) = size
                val (x, y) = offset
                val distance = size.width
                val bounds = size.toRect()
                when (val action = navigator().getAction(Offset(x / w, y / h))) {
                    // 自定义区域里动作为「无」时什么都不做
                    NavigationRegion.NONE -> Unit
                    NavigationRegion.MENU -> onMenuRegionClick()
                    NavigationRegion.NEXT -> {
                        val canPan = if (currentRtl) panRight(distance, bounds) else panLeft(distance, bounds)
                        if (!canPan) moveToNext()
                    }
                    NavigationRegion.PREV -> {
                        val canPan = if (currentRtl) panLeft(distance, bounds) else panRight(distance, bounds)
                        if (!canPan) moveToPrevious()
                    }
                    NavigationRegion.RIGHT -> {
                        if (!panLeft(distance, bounds)) {
                            when (action.pageTurn(currentRtl)) {
                                PageTurnDirection.NEXT -> moveToNext()
                                PageTurnDirection.PREVIOUS -> moveToPrevious()
                                null -> Unit
                            }
                        }
                    }
                    NavigationRegion.LEFT -> {
                        if (!panRight(distance, bounds)) {
                            when (action.pageTurn(currentRtl)) {
                                PageTurnDirection.NEXT -> moveToNext()
                                PageTurnDirection.PREVIOUS -> moveToPrevious()
                                null -> Unit
                            }
                        }
                    }
                }
            }
        }
    }

    Box(
        Modifier.fillMaxSize().zoomable(
            state = zoomableState,
            onClick = onTap.partially1(zoomableState),
            onLongClick = onLongClick,
            onDoubleClick = DoubleTapZoom,
        ),
    ) {
        when (screenPages.size) {
            0 -> Unit
            1 -> PageSlot(screenPages[0], pageLoader, Modifier.fillMaxSize())
            else -> Row(Modifier.fillMaxSize()) {
                // 顺序由 TwoPagePager.pagesAt 决定：LTR 是 [前, 后]，反向模式是 [后, 前]
                PageSlot(screenPages[0], pageLoader, Modifier.weight(1f).fillMaxHeight())
                PageSlot(screenPages[1], pageLoader, Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

@Composable
private fun PageSlot(page: Page, pageLoader: PageLoader, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        PagerItem(
            page = page,
            pageLoader = pageLoader,
            // 双页固定 Fit：两张图各自完整显示，缩放交给外层 zoomable 整屏处理
            contentScale = ContentScale.Fit,
            fillPageHeight = true,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private suspend fun ZoomableState?.panLeft(distance: Float, bounds: Rect): Boolean = if (canPan { it.right - bounds.right }) {
    panBy(Offset(-distance, 0f))
    true
} else {
    false
}

private suspend fun ZoomableState?.panRight(distance: Float, bounds: Rect): Boolean = if (canPan { bounds.left - it.left }) {
    panBy(Offset(distance, 0f))
    true
} else {
    false
}

private inline fun ZoomableState?.canPan(getRemaining: (Rect) -> Float): Boolean {
    contract {
        returns(true) implies (this@canPan != null)
    }
    return this != null && Settings.navigateToPan.value &&
        getRemaining(with(coordinateSystem) { contentBounds(false).rectIn(CoordinateSpace.Viewport) }) > 1f
}

private val TwoPageZoomSpec = ZoomSpec(
    maximum = ZoomLimit(factor = 5f),
    minimum = ZoomLimit(factor = 1f, overzoomEffect = OverzoomEffect.Disabled),
)
