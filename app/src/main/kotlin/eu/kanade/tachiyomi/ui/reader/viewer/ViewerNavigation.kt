package eu.kanade.tachiyomi.ui.reader.viewer

import androidx.annotation.StringRes
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.ui.reader.TapZoneConfig
import eu.kanade.tachiyomi.ui.reader.setting.TappingInvertMode
import eu.kanade.tachiyomi.ui.reader.viewer.navigation.CustomNavigation
import eu.kanade.tachiyomi.ui.reader.viewer.navigation.DisabledNavigation
import eu.kanade.tachiyomi.ui.reader.viewer.navigation.EdgeNavigation
import eu.kanade.tachiyomi.ui.reader.viewer.navigation.KindlishNavigation
import eu.kanade.tachiyomi.ui.reader.viewer.navigation.LNavigation
import eu.kanade.tachiyomi.ui.reader.viewer.navigation.RightAndLeftNavigation
import eu.kanade.tachiyomi.util.lang.invert

abstract class ViewerNavigation {
    sealed class NavigationRegion(@StringRes val nameRes: Int, val colorRes: Int) {
        data object MENU : NavigationRegion(R.string.action_menu, com.hippo.ehviewer.R.color.navigation_menu)
        data object PREV : NavigationRegion(R.string.nav_zone_prev, com.hippo.ehviewer.R.color.navigation_prev)
        data object NEXT : NavigationRegion(R.string.nav_zone_next, com.hippo.ehviewer.R.color.navigation_next)
        data object LEFT : NavigationRegion(R.string.nav_zone_left, com.hippo.ehviewer.R.color.navigation_left)
        data object RIGHT : NavigationRegion(R.string.nav_zone_right, com.hippo.ehviewer.R.color.navigation_right)

        /** 自定义点按区域里的「无」：区域存在但不响应。 */
        data object NONE : NavigationRegion(R.string.nav_action_none, com.hippo.ehviewer.R.color.navigation_menu)
    }

    data class Region(val rect: Rect, val type: NavigationRegion) {
        fun invert(invertMode: TappingInvertMode): Region {
            if (invertMode == TappingInvertMode.NONE) return this
            return copy(rect = rect.invert(invertMode))
        }
    }

    protected abstract val originalRegions: List<Region>

    fun regions(invertMode: TappingInvertMode = TappingInvertMode.NONE) = originalRegions.map { it.invert(invertMode) }

    companion object {
        fun fromPreference(value: Int, isVertical: Boolean, custom: TapZoneConfig? = null) = when (value) {
            1 -> LNavigation
            2 -> KindlishNavigation
            3 -> EdgeNavigation
            4 -> RightAndLeftNavigation
            5 -> DisabledNavigation
            6 -> custom?.let(::CustomNavigation) ?: RightAndLeftNavigation
            else -> if (isVertical) LNavigation else RightAndLeftNavigation
        }
    }
}

typealias NavigationRegions = List<ViewerNavigation.Region>

/** 落空（预设布局的中间区域）按菜单处理；自定义区域的「无」由 NONE 显式表达。 */
fun NavigationRegions.getAction(offset: Offset) = find { offset in it.rect }?.type ?: ViewerNavigation.NavigationRegion.MENU
