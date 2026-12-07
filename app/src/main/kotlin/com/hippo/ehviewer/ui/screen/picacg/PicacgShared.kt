package com.hippo.ehviewer.ui.screen.picacg

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import com.ehviewer.core.source.SourceImage
import com.ehviewer.core.source.picacg.PicacgFake
import com.hippo.ehviewer.picacg.PicacgFakeImages
import com.hippo.ehviewer.picacg.PicacgRepository

/**
 * 哔咔封面/正文图。
 *
 * 真实模式直接交给 Coil（哔咔的图不需要 Referer/token）；内测假数据的地址是
 * `fake-image://`，本地画一张位图，不联网也能把结构看清楚。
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
            if (PicacgRepository.fakeMode() && PicacgFake.isFakeImage(url)) {
                val bitmap = remember(url) {
                    PicacgFakeImages.coverBitmap(url.removePrefix(PicacgFake.IMAGE_SCHEME)).asImageBitmap()
                }
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = contentScale,
                )
            } else {
                AsyncImage(
                    model = url,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = contentScale,
                )
            }
        }
    }
}

/** 热门时段的中文名（站点只有 24 小时 / 7 天 / 30 天，没有全年）。 */
fun picacgPeriodLabel(period: String): String = when (period) {
    "week" -> "本周"
    "month" -> "本月"
    else -> "今日"
}
