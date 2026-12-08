package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import com.ehviewer.core.reader.PageZoom
import com.ehviewer.core.reader.TwoPageGlue
import com.ehviewer.core.reader.TwoPageGlueLayout
import com.ehviewer.core.reader.TwoPagePager
import com.hippo.ehviewer.ios.net.IosLog

/**
 * 双页视图：pager 的单位是「屏」，一屏放 1–2 页。
 *
 * 分屏规则全部来自 core 的 [TwoPagePager]（和 Android 共用一份）：
 * 封面单独一屏、之后每屏两页、末屏单张。这里只负责摆位置，不重新算页。
 *
 * 一屏两页时优先**贴中线**（core 的 [TwoPageGlue]，和 Android 同一份几何）：
 * 两页等高、宽度按各自比例、横向拼起来整块居中，于是中间不会再有一高一矮的缝。
 * 拿不到尺寸、屏幕太窄、或者两页比例差太多（一页被挤成细条）时回退到「各占半屏、各自 Fit」。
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
    /**
     * 是否贴中线。正式包恒 true；冒烟要拍「贴之前」的对照图时传 false。
     *
     * 这是**屏内排版**，和缩放（整屏一起缩）互不影响：缩放永远作用于整屏。
     */
    glueEnabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    // 每页解码出来的宽高比（key = 逻辑页号）。拿不到就没有这个键 → 回退半屏。
    // 不从清单里的 width/height 取：那是下载时记的，转码/重下之后可能对不上。
    val aspects = remember { mutableStateMapOf<Int, Float>() }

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
        BoxWithConstraints(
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
            val density = LocalDensity.current
            val aspectsHere = indices.map { aspects[it] }
            val layout = remember(
                glueEnabled,
                constraints.maxWidth,
                constraints.maxHeight,
                aspectsHere,
            ) {
                if (!glueEnabled) {
                    TwoPageGlueLayout.HalfAndHalf
                } else {
                    TwoPageGlue.compute(
                        viewportWidth = constraints.maxWidth.toFloat(),
                        viewportHeight = constraints.maxHeight.toFloat(),
                        aspects = aspectsHere,
                    )
                }
            }
            // 只给「当前这一屏」打一行（相邻屏会被预载，打出来分不清谁是谁）
            LaunchedEffect(layout, current) {
                if (!current) return@LaunchedEffect
                val mode = when (layout) {
                    is TwoPageGlueLayout.Glued -> "glued"
                    TwoPageGlueLayout.HalfAndHalf -> "half"
                }
                val slots = (layout as? TwoPageGlueLayout.Glued)?.slots
                    ?.joinToString(",") { "${it.width.toInt()}x${it.height.toInt()}" }
                    .orEmpty()
                IosLog.append(
                    "[glue] screen=$screen mode=$mode pages=$indices " +
                        "aspects=${aspectsHere.joinToString(",") { it?.let(::fmtAspect) ?: "null" }} " +
                        "viewport=${constraints.maxWidth}x${constraints.maxHeight} slots=$slots",
                )
            }
            when (layout) {
                // 回退：各占半屏、各自 Fit 居中（贴中线之前的老行为）
                is TwoPageGlueLayout.HalfAndHalf -> Row(modifier = Modifier.fillMaxSize()) {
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
                                onDecoded = { w, h -> recordAspect(aspects, index, w, h) },
                            )
                        }
                    }
                }

                // 贴中线：整块按算出来的尺寸居中，两页等高、宽度按比例，槽宽比就是图的比例
                is TwoPageGlueLayout.Glued -> Row(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .width(with(density) { layout.width.toDp() })
                        .height(with(density) { layout.height.toDp() }),
                ) {
                    layout.slots.forEachIndexed { slotIndex, slot ->
                        val index = indices.getOrNull(slotIndex) ?: return@forEachIndexed
                        Box(modifier = Modifier.weight(slot.width).fillMaxHeight()) {
                            ReaderPageView(
                                page = pages[index],
                                index = index,
                                modifier = Modifier.fillMaxSize(),
                                // 槽的宽高比就是这张图的比例：铺满不裁不缩
                                contentScale = ContentScale.FillBounds,
                                onDecoded = { w, h -> recordAspect(aspects, index, w, h) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 四位小数的比例文本。
 *
 * 不能用 `"%.4f".format(v)`：那是 JVM 专有 API，K/N 直接编不过（清单那边踩过一次）。
 */
private fun fmtAspect(v: Float): String = (kotlin.math.round(v * 10000f) / 10000f).toString()

/** 记下这一页解码出来的宽高比；尺寸无效就删掉（下回走回退）。 */
private fun recordAspect(aspects: MutableMap<Int, Float>, index: Int, width: Int, height: Int) {
    val aspect = TwoPageGlue.aspectOf(width, height)
    if (aspect == null) {
        aspects.remove(index)
    } else if (aspects[index] != aspect) {
        aspects[index] = aspect
        IosLog.append("[glue] page $index decoded ${width}x$height aspect=${fmtAspect(aspect)}")
    }
}
