package com.hippo.ehviewer.ui.reader

import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion

/**
 * 自定义点按区域的动作。
 *
 * 比 [NavigationRegion] 少一个维度：这里的动作是语义的（上一页/下一页/菜单/无），
 * 不区分物理左右，所以 RTL 下不需要翻转。
 */
enum class TapZoneAction {
    PREV,
    NEXT,
    MENU,
    NONE,
    ;

    /** 映射到现有区域体系；[NONE] 映射成不响应的 [NavigationRegion.NONE]。 */
    val region: NavigationRegion
        get() = when (this) {
            PREV -> NavigationRegion.PREV
            NEXT -> NavigationRegion.NEXT
            MENU -> NavigationRegion.MENU
            NONE -> NavigationRegion.NONE
        }

    companion object {
        fun fromValue(value: Int): TapZoneAction = entries.getOrElse(value) { PREV }
    }
}

/**
 * 自定义点按热区配置。
 *
 * @param edgePercent 左右热区各占屏宽的百分比，0..45（中间自动占剩余，最少 10%）
 */
data class TapZoneConfig(
    val edgePercent: Int = DEFAULT_EDGE_PERCENT,
    val left: TapZoneAction = TapZoneAction.PREV,
    val center: TapZoneAction = TapZoneAction.MENU,
    val right: TapZoneAction = TapZoneAction.NEXT,
) {
    val edgeFraction: Float
        get() = edgePercent.coerceIn(0, MAX_EDGE_PERCENT) / 100f

    companion object {
        const val MAX_EDGE_PERCENT = 45
        const val DEFAULT_EDGE_PERCENT = 20
    }
}

/**
 * 归一化横坐标 → 动作，纯函数，UI 与单测共用。
 *
 * 与 [eu.kanade.tachiyomi.ui.reader.viewer.navigation.CustomNavigation] 生成的矩形语义一致：
 * 左区 `[0, edge)`、中区 `[edge, 1-edge)`、右区 `[1-edge, 1]`（Rect 右开）。
 * RTL 不翻转：动作是语义的上一页/下一页，归属由配置决定。
 */
fun resolveTapZone(xFraction: Float, config: TapZoneConfig): TapZoneAction {
    val edge = config.edgeFraction
    val x = xFraction.coerceIn(0f, 1f)
    return when {
        x < edge -> config.left
        x < 1f - edge -> config.center
        else -> config.right
    }
}
