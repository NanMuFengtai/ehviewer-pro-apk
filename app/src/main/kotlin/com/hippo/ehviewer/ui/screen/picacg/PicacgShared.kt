package com.hippo.ehviewer.ui.screen.picacg

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import com.ehviewer.core.source.SourceImage

/**
 * 哔咔封面/正文图。
 *
 * 直接交给 Coil（哔咔的图不需要 Referer/token），URL 和鉴权头都由源那边带过来。
 */
@Composable
fun PicacgImage(
    image: SourceImage?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val url = image?.primaryUrl
    Box(modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        if (url != null) {
            AsyncImage(
                model = url,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
            )
        }
    }
}

/** 热门时段的中文名（站点只有 24 小时 / 7 天 / 30 天，没有全年）。 */
fun picacgPeriodLabel(period: String): String = when (period) {
    "week" -> "本周"
    "month" -> "本月"
    else -> "今日"
}
