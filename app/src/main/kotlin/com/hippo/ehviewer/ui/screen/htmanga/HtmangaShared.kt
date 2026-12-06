package com.hippo.ehviewer.ui.screen.htmanga

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import com.ehviewer.core.source.SourceImage
import kotlinx.serialization.Serializable

const val HTMANGA_MODE_LATEST = 0
const val HTMANGA_MODE_CATEGORY = 1

@Serializable
data class HtmangaListArgs(
    val mode: Int = HTMANGA_MODE_LATEST,
    /** 分类 id（见 HtmangaEndpoints.categories）；-1 表示没选。 */
    val category: Int = -1,
    val initialQuery: String = "",
)

@Serializable
data class HtmangaDetailArgs(val id: String)

/**
 * wnacg 的封面没有防盗链，直接把 URL 交给 Coil 就行，不用像 hitomi 那样自己带头下载。
 */
@Composable
fun HtmangaCover(
    image: SourceImage?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    Box(modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        val url = image?.primaryUrl
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = url,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
            )
        }
    }
}
