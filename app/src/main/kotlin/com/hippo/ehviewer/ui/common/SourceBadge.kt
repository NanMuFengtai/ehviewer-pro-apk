package com.hippo.ehviewer.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.ui.main.SiteAccent

/**
 * 合并列表里的源标记：一个圆角小标签，一个字 + 该源色（双编码，见
 * docs/design/IA-UNIFIED.md §2.1）。
 *
 * 为什么不用色点：六个源里 E 站橙和哔咔品红在低亮度下会糊成一片，
 * 而且色盲用户完全没有信息；标签里带一个字，颜色只是辅助。
 */
@Composable
fun SourceBadge(site: Int, modifier: Modifier = Modifier) {
    val accent = SiteAccent.of(site)
    // 默认参数里不能调 @Composable，所以在函数体里读主题
    val dark = isDarkTheme()
    Box(
        modifier = modifier
            .background(accent.copy(alpha = 0.12f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    ) {
        Text(
            text = sourceInitial(site),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            letterSpacing = 0.3.sp,
            // 浅色用该源深色态、深色用该源亮态；直接用 onColor 太黑，这里压一档
            color = if (dark) accent else accent.copy(alpha = 0.9f).darken(),
        )
    }
}

/** 单个汉字/字母，一眼能认出是哪个源。 */
fun sourceInitial(site: Int): String = when (site) {
    Sites.EH -> "E"
    Sites.NHENTAI -> "N"
    Sites.HITOMI -> "H"
    Sites.HTMANGA -> "漫"
    Sites.JM -> "禁"
    Sites.PICACG -> "哔"
    else -> "?"
}

/** 六源的中文名，筛选用。 */
fun sourceLabel(site: Int): String = when (site) {
    Sites.EH -> "E-Hentai"
    Sites.NHENTAI -> "nhentai"
    Sites.HITOMI -> "hitomi"
    Sites.HTMANGA -> "绅士漫画"
    Sites.JM -> "禁漫"
    Sites.PICACG -> "哔咔"
    else -> "未知"
}

/** 深色模式下标签字色用亮态，浅色压暗一点才在 12% 底色上看得清。 */
private fun Color.darken(): Color = Color(red * 0.72f, green * 0.72f, blue * 0.72f, alpha)

@Composable
private fun isDarkTheme(): Boolean = MaterialTheme.colorScheme.surface.luminance() < 0.5f

private fun Color.luminance(): Float = 0.299f * red + 0.587f * green + 0.114f * blue
