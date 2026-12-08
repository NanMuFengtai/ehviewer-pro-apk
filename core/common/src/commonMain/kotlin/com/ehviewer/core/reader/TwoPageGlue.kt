package com.ehviewer.core.reader

/** 贴中线布局里的一页尺寸，单位是像素。 */
data class GlueSlot(
    val width: Float,
    val height: Float,
) {
    val aspect: Float get() = if (height <= 0f) 0f else width / height
}

/** 一屏两页怎么摆。 */
sealed interface TwoPageGlueLayout {
    /** 两张图等高、左右贴着中线拼在一起，整体在屏内居中。 */
    data class Glued(val slots: List<GlueSlot>) : TwoPageGlueLayout {
        val width: Float get() = slots.sumOf { it.width.toDouble() }.toFloat()
        val height: Float get() = slots.firstOrNull()?.height ?: 0f
    }

    /** 回退到「各自占半屏、各自 Fit 居中」。 */
    data object HalfAndHalf : TwoPageGlueLayout
}

/**
 * 双页「贴中线」的几何计算。
 *
 * 现在的一屏两页是两个等宽的槽、各自 Fit 居中，图比槽窄的时候中间就留一条缝；
 * 贴中线改成：两页**等高**，宽度按各自宽高比，横向拼起来整块居中，
 * 整块比屏幕宽时一起缩小（高度随之变小），于是两页永远贴在一起。
 *
 * 太窄的屏、或者两页比例差太多（一张被挤成细条）时回退到原来的一半一半。
 */
object TwoPageGlue {
    /** 一页最窄不能低于屏宽的这个比例，否则一页会变成细条。 */
    const val MIN_SLOT_FRACTION: Float = 0.28f

    /** 宽高比的合理范围，超出当脏数据（0、负数、NaN、异常长条）。 */
    const val MIN_ASPECT: Float = 0.05f
    const val MAX_ASPECT: Float = 20f

    /**
     * @param aspects 这一屏各页的宽高比（宽/高）；拿不到尺寸的传 null。
     * @param minSlotFraction 一页最窄占屏宽的比例，默认 [MIN_SLOT_FRACTION]。
     */
    fun compute(
        viewportWidth: Float,
        viewportHeight: Float,
        aspects: List<Float?>,
        minSlotFraction: Float = MIN_SLOT_FRACTION,
    ): TwoPageGlueLayout {
        // 单张（封面、末屏）不走这条路：单张本来就整屏居中 Fit
        if (aspects.size != 2) return TwoPageGlueLayout.HalfAndHalf
        if (viewportWidth <= 0f || viewportHeight <= 0f) return TwoPageGlueLayout.HalfAndHalf
        val first = aspects[0].sanitized() ?: return TwoPageGlueLayout.HalfAndHalf
        val second = aspects[1].sanitized() ?: return TwoPageGlueLayout.HalfAndHalf
        val total = first + second
        // 等高 h 时整块是 h*total 宽；同时塞进屏宽和屏高
        val height = minOf(viewportHeight, viewportWidth / total)
        if (height <= 0f || !height.isFinite()) return TwoPageGlueLayout.HalfAndHalf
        val firstWidth = height * first
        val secondWidth = height * second
        if (minOf(firstWidth, secondWidth) < viewportWidth * minSlotFraction) {
            return TwoPageGlueLayout.HalfAndHalf
        }
        return TwoPageGlueLayout.Glued(
            listOf(
                GlueSlot(firstWidth, height),
                GlueSlot(secondWidth, height),
            ),
        )
    }

    private fun Float?.sanitized(): Float? = this?.takeIf { it.isFinite() && it in MIN_ASPECT..MAX_ASPECT }

    /**
     * 解码出来的像素尺寸 → 宽高比；拿不到或尺寸/比例离谱时返回 null（走半屏回退）。
     *
     * 两端都从**解码结果**取尺寸，不从清单里猜：清单里的 `width/height` 是下载时记的，
     * 转码/重下之后可能对不上，而贴中线算错一格就是一条缝。
     */
    fun aspectOf(width: Int, height: Int): Float? =
        if (width <= 0 || height <= 0) null else (width.toFloat() / height).sanitized()
}
