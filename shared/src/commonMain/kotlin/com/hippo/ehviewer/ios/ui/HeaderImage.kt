package com.hippo.ehviewer.ios.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.network.httpHeaders
import coil3.request.ImageRequest

/**
 * 带请求头的图片。
 *
 * 为什么不能直接把 URL 丢给 AsyncImage：hitomi 的图和缩略图**必须**带
 * `Referer: https://hitomi.la/`，否则返回 404。Coil 的请求头是挂在
 * [ImageRequest] 上的，所以要自己建 request，不能只传字符串。
 *
 * 注意别把 hitomi 的头挂到全局 ImageLoader 上——E/N/禁 三个站的图床会因此拿到
 * 一串没用的头，而且以后跨站缓存（同一个 key）会互相污染。
 */
@Composable
fun HeaderImage(
    url: String,
    headers: Map<String, String> = emptyMap(),
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
    modifier: Modifier = Modifier,
) {
    if (url.isBlank()) return
    val context = LocalPlatformContext.current
    // headers 是 Map，equals 可行；URL 和图头一起当缓存 key
    val model = remember(url, headers) {
        val builder = ImageRequest.Builder(context).data(url)
        if (headers.isNotEmpty()) {
            builder.httpHeaders(*headers.map { it.key to it.value }.toTypedArray())
        }
        builder.build()
    }
    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        contentScale = contentScale,
        modifier = modifier,
    )
}
