package com.hippo.ehviewer.ios.ui

import com.hippo.ehviewer.ios.store.Prefs

/**
 * iOS 阅读器的设置项。
 *
 * 键名沿用原来就有的 `reader.horizontal`，其余是本批新增。
 * 和 Android 的 `Settings.*` 一一对应（音量键那几项 iOS 没有，不实现）。
 */
object ReaderPrefs {
    private const val KEY_HORIZONTAL = "reader.horizontal"
    private const val KEY_TWO_PAGE = "reader.twoPage"
    private const val KEY_TWO_PAGE_REVERSED = "reader.twoPageReversed"
    private const val KEY_TWO_PAGE_COVER_ALONE = "reader.twoPageCoverAlone"
    private const val KEY_AUTO_PAGE = "reader.autoPage"
    private const val KEY_AUTO_INTERVAL = "reader.autoPageInterval"
    private const val KEY_AUTO_LOOP = "reader.autoPageLoop"
    private const val KEY_AUTO_NEXT_CHAPTER = "reader.autoNextChapter"
    private const val KEY_BRIGHTNESS = "reader.brightness"
    private const val KEY_BRIGHTNESS_VALUE = "reader.brightnessValue"
    private const val KEY_TAP_PRESET = "reader.tapPreset"
    private const val KEY_TAP_INVERT = "reader.tapInvert"

    private fun bool(key: String) = Prefs.getString(key) == "1"

    /** 横向翻页；否则是纵向连续滚动。 */
    var horizontal: Boolean
        get() = bool(KEY_HORIZONTAL)
        set(value) = Prefs.putString(KEY_HORIZONTAL, if (value) "1" else "0")

    /** 双页（只对横向有效）。 */
    var twoPage: Boolean
        get() = bool(KEY_TWO_PAGE)
        set(value) = Prefs.putString(KEY_TWO_PAGE, if (value) "1" else "0")

    /** 双页反向（从右往左读）：翻页方向反、一屏内先读的页在右。 */
    var twoPageReversed: Boolean
        get() = bool(KEY_TWO_PAGE_REVERSED)
        set(value) = Prefs.putString(KEY_TWO_PAGE_REVERSED, if (value) "1" else "0")

    /**
     * 双页时第 1 页（封面）单独占一屏。
     *
     * 语义和 Android 的 `Settings.twoPageCoverAlone` 一致，**默认 true**：
     * 封面通常只有一张、且画幅和正文不一样，和正文拼一屏会两边都变形。
     * 没存过这个键时按 true 处理（[bool] 对空键返回 false，所以这里单独写）。
     */
    var twoPageCoverAlone: Boolean
        get() = Prefs.getString(KEY_TWO_PAGE_COVER_ALONE)?.let { it == "1" } ?: true
        set(value) = Prefs.putString(KEY_TWO_PAGE_COVER_ALONE, if (value) "1" else "0")

    var autoPage: Boolean
        get() = bool(KEY_AUTO_PAGE)
        set(value) = Prefs.putString(KEY_AUTO_PAGE, if (value) "1" else "0")

    /** 自动翻页间隔（秒），3–60。 */
    var autoPageInterval: Int
        get() = (Prefs.getString(KEY_AUTO_INTERVAL)?.toIntOrNull() ?: 5).coerceIn(3, 60)
        set(value) = Prefs.putString(KEY_AUTO_INTERVAL, value.coerceIn(3, 60).toString())

    var autoPageLoop: Boolean
        get() = bool(KEY_AUTO_LOOP)
        set(value) = Prefs.putString(KEY_AUTO_LOOP, if (value) "1" else "0")

    /**
     * 读完自动进下一话（默认**关**，和 Android 的 `reader_auto_next_chapter` 同缺省）。
     *
     * 语义：多话本停在末屏两秒 → 自动载入下一话第 1 页；中途碰一下屏幕就不跳。
     * 判据在 core 的 `AutoNextChapter`（两端共用），这里只管存。
     */
    var autoNextChapter: Boolean
        get() = bool(KEY_AUTO_NEXT_CHAPTER)
        set(value) = Prefs.putString(KEY_AUTO_NEXT_CHAPTER, if (value) "1" else "0")

    /** 自定义亮度开关。 */
    var brightness: Boolean
        get() = bool(KEY_BRIGHTNESS)
        set(value) = Prefs.putString(KEY_BRIGHTNESS, if (value) "1" else "0")

    /** 自定义亮度值 0.1–1.0；下限不是 0，避免一片黑。 */
    var brightnessValue: Float
        get() = (Prefs.getString(KEY_BRIGHTNESS_VALUE)?.toFloatOrNull() ?: 1f).coerceIn(0.1f, 1f)
        set(value) = Prefs.putString(KEY_BRIGHTNESS_VALUE, value.coerceIn(0.1f, 1f).toString())

    /** 点按区域预设：0 自动（横向左右 / 纵向 L 形）、1 L 形、2 Kindlish、3 Edge、4 左右、5 关闭。 */
    var tapPreset: Int
        get() = (Prefs.getString(KEY_TAP_PRESET)?.toIntOrNull() ?: 0).coerceIn(0, 5)
        set(value) = Prefs.putString(KEY_TAP_PRESET, value.coerceIn(0, 5).toString())

    /** 点按区域反向：0 不反转、1 水平、2 垂直、3 双向（和 Android 的 TappingInvertMode 对齐）。 */
    var tapInvert: Int
        get() = (Prefs.getString(KEY_TAP_INVERT)?.toIntOrNull() ?: 0).coerceIn(0, 3)
        set(value) = Prefs.putString(KEY_TAP_INVERT, value.coerceIn(0, 3).toString())
}
