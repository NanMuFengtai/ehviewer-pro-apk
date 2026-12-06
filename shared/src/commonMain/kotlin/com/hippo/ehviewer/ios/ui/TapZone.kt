package com.hippo.ehviewer.ios.ui

/**
 * 点按区域：把一次点击的归一化坐标换算成一个动作。
 *
 * 纯函数、不依赖 Compose，方便单测；坐标一律是 0..1 的相对值（左上角原点）。
 * 预设和 Android 的 `ViewerNavigation` 对齐（L 形 / Kindlish / Edge / 左右 / 关闭），
 * Android 的 4 种反向模式 iOS 这批不做（设置里不出现），保留预设本身的语义。
 */
enum class TapAction {
    /** 上一页 / 上一屏。 */
    PREV,

    /** 下一页 / 下一屏。 */
    NEXT,

    /** 呼出/隐藏工具栏。 */
    MENU,

    /** 什么都不做（关闭预设时）。 */
    NONE,
}

/** 预设。数值和 [ReaderPrefs.tapPreset] 一致。 */
enum class TapPreset(val value: Int) {
    /** 0：横向用「左右」，纵向用「L 形」（Android 的默认行为）。 */
    AUTO(0),
    L_SHAPED(1),
    KINDLISH(2),
    EDGE(3),
    LEFT_RIGHT(4),
    DISABLED(5),
    ;

    companion object {
        fun fromValue(value: Int): TapPreset = entries.firstOrNull { it.value == value } ?: AUTO
    }
}

/**
 * 反向模式。数值和 [ReaderPrefs.tapInvert] 一致，也和 Android 的 `TappingInvertMode` 对齐。
 *
 * 实现方式和 Android 一致：不是换动作，而是把点击坐标镜像过去再解析，
 * 所以对任意预设都成立（水平镜像 = 左右区域互换，垂直镜像 = 上下区域互换）。
 */
enum class TapInvert(val value: Int) {
    NONE(0),
    HORIZONTAL(1),
    VERTICAL(2),
    BOTH(3),
    ;

    companion object {
        fun fromValue(value: Int): TapInvert = entries.firstOrNull { it.value == value } ?: NONE
    }
}

/** 给设置页显示的名字。 */
fun TapInvert.label(): String = when (this) {
    TapInvert.NONE -> "不反转"
    TapInvert.HORIZONTAL -> "水平"
    TapInvert.VERTICAL -> "垂直"
    TapInvert.BOTH -> "双向"
}

/**
 * 解析点击动作。
 *
 * @param preset 设置里的预设
 * @param vertical 是否纵向连续滚动（影响 AUTO 的取法）
 * @param x 0..1
 * @param y 0..1
 * @param invert 反向模式：先把坐标镜像再查区域
 */
fun resolveTapAction(
    preset: TapPreset,
    vertical: Boolean,
    x: Float,
    y: Float,
    invert: TapInvert = TapInvert.NONE,
): TapAction {
    val mx = if (invert == TapInvert.HORIZONTAL || invert == TapInvert.BOTH) 1f - x else x
    val my = if (invert == TapInvert.VERTICAL || invert == TapInvert.BOTH) 1f - y else y
    val actual = if (preset == TapPreset.AUTO) {
        if (vertical) TapPreset.L_SHAPED else TapPreset.LEFT_RIGHT
    } else {
        preset
    }
    return when (actual) {
        TapPreset.DISABLED -> TapAction.NONE
        TapPreset.LEFT_RIGHT -> when {
            mx < 1f / 3f -> TapAction.PREV
            mx > 2f / 3f -> TapAction.NEXT
            else -> TapAction.MENU
        }

        // L 形：左边 1/3 整列为上一页；上下两条为菜单；中部右侧为下一页
        TapPreset.L_SHAPED -> when {
            mx < 1f / 3f -> TapAction.PREV
            my > 2f / 3f -> TapAction.NEXT
            mx > 2f / 3f -> TapAction.NEXT
            else -> TapAction.MENU
        }

        // Kindlish：右上大块下一页，左下角上一页，其余菜单
        TapPreset.KINDLISH -> when {
            mx < 1f / 3f && my > 1f / 3f -> TapAction.PREV
            my < 2f / 3f -> TapAction.NEXT
            else -> TapAction.MENU
        }

        // Edge：左右各 1/4 为翻页，中间菜单
        TapPreset.EDGE -> when {
            mx < 0.25f -> TapAction.PREV
            mx > 0.75f -> TapAction.NEXT
            else -> TapAction.MENU
        }

        TapPreset.AUTO -> TapAction.MENU
    }
}

/** 给设置页显示的名字。 */
fun TapPreset.label(): String = when (this) {
    TapPreset.AUTO -> "自动"
    TapPreset.L_SHAPED -> "L 形"
    TapPreset.KINDLISH -> "Kindlish"
    TapPreset.EDGE -> "边缘"
    TapPreset.LEFT_RIGHT -> "左右"
    TapPreset.DISABLED -> "关闭"
}
