package com.ehviewer.core.reader

import kotlin.math.abs

/**
 * 阅读器缩放的纯逻辑（iOS 和 Android 共用一份判据）。
 *
 * 只管「缩放态怎么变」和「这一刻该不该翻页」，不碰手势、不碰 Compose：
 * Android 有自己的 `Zoomable`，iOS 用 `detectTransformGestures` 那一套，
 * 但**上限/下限、平移边界、双击切换、缩放中不翻页**这些规则必须同口径。
 *
 * 坐标系约定：内容按 viewport 居中，`offsetX/offsetY` 是相对居中的平移量（像素）。
 * 缩放 k 倍时，内容比 viewport 多出来的部分两边各 `(k-1)/2 * viewport`，
 * 所以平移量只能落在这个范围内——超出就露黑边。
 */
data class PageZoom(
    val scale: Float = MIN_SCALE,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    /** 是否处于缩放态（留一点浮点余量，1.01 以下都当没缩放）。 */
    val zoomed: Boolean get() = scale > MIN_SCALE + ZOOM_EPSILON

    companion object {
        /** 最小缩放：1 = 原始大小（铺满屏幕）。 */
        const val MIN_SCALE = 1f

        /** 最大缩放：4x，再大就糊得没意义了。 */
        const val MAX_SCALE = 4f

        /** 双击后落到的比例（Android 是 2.5x，两边统一）。 */
        const val DOUBLE_TAP_SCALE = 2.5f

        /** 浮点余量：1.0 与 1.0000001 视为同一种状态。 */
        const val ZOOM_EPSILON = 0.01f

        /** 未缩放。 */
        val NONE = PageZoom()
    }
}

object PageZoomRules {

    fun clampScale(value: Float): Float = value.coerceIn(PageZoom.MIN_SCALE, PageZoom.MAX_SCALE)

    /** 某一轴上允许的最大平移量；未缩放时是 0。 */
    fun maxOffset(scale: Float, viewport: Float): Float {
        if (scale <= PageZoom.MIN_SCALE + PageZoom.ZOOM_EPSILON) return 0f
        return (scale - 1f) / 2f * viewport
    }

    /**
     * 捏合 + 拖动一步之后的状态。
     *
     * - 缩放比例夹在 [PageZoom.MIN_SCALE]..[PageZoom.MAX_SCALE]；
     * - 平移量按当前比例夹到边界，**缩放回 1 时平移一起归零**（否则会留一个偏移的黑边）；
     * - 未缩放时的单指拖动不产生任何变化（否则页面会自己漂）。
     */
    fun apply(
        current: PageZoom,
        panX: Float,
        panY: Float,
        zoomChange: Float,
        viewportWidth: Float,
        viewportHeight: Float,
    ): PageZoom {
        val scale = clampScale(current.scale * zoomChange)
        if (scale <= PageZoom.MIN_SCALE + PageZoom.ZOOM_EPSILON) return PageZoom.NONE
        val maxX = maxOffset(scale, viewportWidth)
        val maxY = maxOffset(scale, viewportHeight)
        // 只在已缩放时接受平移：从 1x 开始的单指拖动是翻页，不是平移
        val baseX = if (current.zoomed) current.offsetX else 0f
        val baseY = if (current.zoomed) current.offsetY else 0f
        return PageZoom(
            scale = scale,
            offsetX = (baseX + panX).coerceIn(-maxX, maxX),
            offsetY = (baseY + panY).coerceIn(-maxY, maxY),
        )
    }

    /** 双击：已缩放就还原，否则放大到 [PageZoom.DOUBLE_TAP_SCALE]（居中）。 */
    fun doubleTap(current: PageZoom): PageZoom = if (current.zoomed) PageZoom.NONE else PageZoom(scale = PageZoom.DOUBLE_TAP_SCALE)

    /**
     * 缩放态下要不要吃掉翻页手势。
     *
     * 只要还在缩放态就吃掉——包括「已经拖到边界继续拖」那一下。
     * 边界处**不翻页**是 Android 手势矩阵里明确验过的行为，别以为到头了就该翻。
     */
    fun suppressesPageTurn(current: PageZoom): Boolean = current.zoomed

    /** 翻页 / 切话后的复位值。 */
    fun reset(): PageZoom = PageZoom.NONE
}

/**
 * 缩放态的归属：**按屏**，不按页。
 *
 * 双页模式一屏放两张图，如果按页各存一份缩放态，拖动时两张会各缩各的、边界也对不上，
 * 看起来像被撕成两半。所以一屏（可能 1 页，也可能 2 页）共用**一份**缩放态，
 * 缩放/平移作用在整屏上——和 Android `TwoPageGlue` 的贴合口径一致。
 *
 * [pager] 为 null 时是单页模式：一页一屏，归属就是页本身。
 */
data class ZoomOwner(
    /** 归属的屏号（单页模式等于页号）。 */
    val screen: Int,
    /** 这一屏上的逻辑页；双页是 `[1, 2]` 这种，封面屏只有 `[0]`。 */
    val pages: List<Int>,
) {
    /** 这一屏放几页。 */
    val pagesPerScreen: Int get() = pages.size
}

/**
 * 某一页的缩放归属屏。
 *
 * 双页的两页返回**同一个** [ZoomOwner]（`screen` 相同），单页模式每一页各归各的屏。
 */
fun zoomOwnerOf(pager: TwoPagePager?, page: Int): ZoomOwner = if (pager == null) {
    ZoomOwner(screen = page, pages = listOf(page))
} else {
    val screen = pager.pageToScreen(page)
    ZoomOwner(screen = screen, pages = pager.pagesAt(screen))
}

/**
 * 纵向连续滚动里，这次拖动该不该算「横向平移」。
 *
 * 条漫是一根长条：上下拖动必须留给列表滚，不能拿来平移内容（否则缩放后上下拖会卡住）。
 * 只在「横向分量更大」时才算平移；一样大（45°）时让给滚动。
 */
fun isHorizontalPan(panX: Float, panY: Float): Boolean = abs(panX) > abs(panY)
