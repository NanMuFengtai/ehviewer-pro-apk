package com.ehviewer.core.reader

/**
 * 解码出来的图「能不能用」——按宽高判，不看「解出来了没有」。
 *
 * 背景（书虫在 Android 上挖到的）：`BitmapFactory` 对**截断的 jpg** 有时会返回一张
 * 1×1 或灰色的图，`decodeStream` 不报错。只看「返回了 bitmap」就会把坏图当成功，
 * 用户看到一整屏灰。iOS 这边 Skia 也可能给出 1×1 或 0 宽的退化结果，判据要一起用。
 */
object DecodedImage {

    /** 小于这个尺寸的结果一律当失败（1×1、2×2 这种都是解码退化）。 */
    const val MIN_EDGE = 2

    /** 单边最大：再大按坏数据/攻击处理（正常人不会下 2 万像素宽的页）。 */
    const val MAX_EDGE = 20_000

    /** 总像素上限（约 40MP）；超过它就别解像素了，先当坏图。 */
    const val MAX_PIXELS = 40_000_000L

    fun isUsable(width: Int, height: Int): Boolean {
        if (width < MIN_EDGE || height < MIN_EDGE) return false
        if (width > MAX_EDGE || height > MAX_EDGE) return false
        return width.toLong() * height.toLong() <= MAX_PIXELS
    }
}
