package eu.kanade.tachiyomi.ui.reader.viewer.navigation

import androidx.compose.ui.geometry.Rect
import com.hippo.ehviewer.ui.reader.TapZoneConfig
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation

/**
 * 自定义点按区域（预设里的第 6 种）。
 *
 * 只是按 [TapZoneConfig] 生成三块矩形，复用现有 [ViewerNavigation] 的区域分发；
 * [TapZoneConfig] 里动作为 NONE 的区域不生成，点按落空返回 null（无动作）。
 */
class CustomNavigation(private val config: TapZoneConfig) : ViewerNavigation() {
    override val originalRegions: List<Region> = listOf(
        Region(Rect(0f, 0f, config.edgeFraction, 1f), config.left.region),
        Region(Rect(config.edgeFraction, 0f, 1f - config.edgeFraction, 1f), config.center.region),
        Region(Rect(1f - config.edgeFraction, 0f, 1f, 1f), config.right.region),
    )
}
