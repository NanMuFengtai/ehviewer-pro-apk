package com.hippo.ehviewer.ui.screen.hitomi

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import com.ehviewer.core.source.SourceImage
import com.hippo.ehviewer.hitomi.HitomiImages
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

const val HITOMI_MODE_LATEST = "latest"
const val HITOMI_MODE_POPULAR = "popular"
const val HITOMI_MODE_TAGS = "tags"

@Serializable
data class HitomiListArgs(
    val mode: String = HITOMI_MODE_LATEST,
    val period: String = "today",
    val tagNamespace: String = "",
    val tagName: String = "",
    val initialQuery: String = "",
)

@Serializable
data class HitomiDetailArgs(val id: String)

/**
 * hitomi 图片必须带 `Referer: https://hitomi.la/`，Coil 的网络层拿不到 core 模型里的头，
 * 所以封面由我们自己按头下载成字节再交给 Coil 解码，顺带走一层内存 LRU。
 */
@Composable
fun HitomiCover(
    image: SourceImage?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val url = image?.primaryUrl
    var bytes by remember(url) { mutableStateOf(url?.let(HitomiImages::cachedCover)) }
    LaunchedEffect(image?.primaryUrl) {
        if (bytes == null && image != null) {
            bytes = try {
                HitomiImages.cover(image)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        }
    }
    Box(modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        if (bytes != null) {
            AsyncImage(
                model = bytes,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
            )
        }
    }
}

/** 热门时段的中文名。 */
fun hitomiPeriodLabel(period: String): String = when (period) {
    "week" -> "本周"
    "month" -> "本月"
    "year" -> "全年"
    else -> "今日"
}
