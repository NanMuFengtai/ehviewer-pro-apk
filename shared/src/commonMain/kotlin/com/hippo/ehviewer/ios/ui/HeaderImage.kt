package com.hippo.ehviewer.ios.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest

/**
 * 带请求头的图片。
 *
 * 为什么不能直接把 URL 丢给 AsyncImage：hitomi 的图和缩略图**必须**带
 * `Referer: https://hitomi.la/`，否则返回 404。Coil 的请求头挂在
 * [ImageRequest] 上（`coil3.network.httpHeaders` 只收 `NetworkHeaders`，
 * 没有 vararg 重载），所以这里自己拼。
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
            val networkHeaders = NetworkHeaders.Builder().apply {
                headers.forEach { (name, value) -> set(name, value) }
            }.build()
            builder.httpHeaders(networkHeaders)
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
