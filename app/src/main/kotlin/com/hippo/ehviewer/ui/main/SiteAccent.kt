package com.hippo.ehviewer.ui.main

import androidx.compose.ui.graphics.Color
import com.hippo.ehviewer.Sites

/**
 * 每个内容源一个主色。
 *
 * 抽屉底色、胶囊指示块都会用它，切换站点时颜色平滑过渡，
 * 这样「从 E 滑到 N」时背后那层背景是跟着一起变的，不是硬切。
 */
object SiteAccent {
    val EH = Color(0xFFE39A3B)
    val NHENTAI = Color(0xFFE0678A)
    val JM = Color(0xFF7E6BD6)
    val HITOMI = Color(0xFF4E9FB8)
    val HTMANGA = Color(0xFF4FA97E)
    val PICACG = Color(0xFFC25FB8)

    /**
     * 站点色块上的字色。
     *
     * 站点色都是中高明度的，白字在上面只有 2:1 左右，等于看不见；所以每个站点配一个
     * 深色 ink。规范见 docs/design/DESIGN-SPEC.md §1.4。
     */
    fun onColor(site: Int): Color = when (site) {
        Sites.EH -> Color(0xFF2A1A05)
        Sites.NHENTAI -> Color(0xFF2A0A14)
        Sites.JM -> Color(0xFF0B0722)
        Sites.HITOMI -> Color(0xFF06181D)
        Sites.HTMANGA -> Color(0xFF04180F)
        Sites.PICACG -> Color(0xFF20051D)
        else -> Color(0xFF2A1A05)
    }

    fun of(site: Int): Color = when (site) {
        Sites.EH -> EH
        Sites.NHENTAI -> NHENTAI
        Sites.JM -> JM
        Sites.HITOMI -> HITOMI
        Sites.HTMANGA -> HTMANGA
        Sites.PICACG -> PICACG
        else -> EH
    }
}
