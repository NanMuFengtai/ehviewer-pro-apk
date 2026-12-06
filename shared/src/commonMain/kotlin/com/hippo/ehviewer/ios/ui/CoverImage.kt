package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import com.hippo.ehviewer.ios.source.CoverCache

/**
 * 封面图：先过磁盘缓存，未命中再按 url + headers 下载并落盘。
 *
 * 为什么要绕开 Coil 的网络层：hitomi 的缩略图必须带 `Referer: https://hitomi.la/`，
 * 而且封面要能被 App 自己的盘缓存拿住（二次启动不再发请求）。Coil 的内存缓存管不了
 * 进程重启，所以字节自己取，取到后交给 Coil 只做解码与内存缓存。
 *
 * 下载失败时降级成原来的网络加载（不阻塞列表）。
 */
@Composable
fun CoverImage(
    url: String,
    headers: Map<String, String> = emptyMap(),
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
    modifier: Modifier = Modifier,
) {
    if (url.isBlank()) {
        Box(modifier = modifier.background(androidx.compose.material3.MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)))
        return
    }
    // picacg 假数据：fake-image: 不能走盘缓存/网络，直接交给 Coil（FakeImageMapper 认得）
    if (com.ehviewer.core.source.picacg.PicacgFake.isFakeImage(url)) {
        HeaderImage(
            url = url,
            headers = headers,
            contentDescription = contentDescription,
            contentScale = contentScale,
            modifier = modifier,
        )
        return
    }
    var bytes by remember(url, headers) { mutableStateOf<ByteArray?>(null) }
    var failed by remember(url, headers) { mutableStateOf(false) }

    LaunchedEffect(url, headers) {
        runCatching { CoverCache.load(url, headers) }
            .onSuccess { bytes = it }
            .onFailure { failed = true }
    }

    val data = bytes
    when {
        data != null -> AsyncImage(
            model = data,
            contentDescription = contentDescription,
            contentScale = contentScale,
            modifier = modifier,
        )

        failed -> HeaderImage(
            url = url,
            headers = headers,
            contentDescription = contentDescription,
            contentScale = contentScale,
            modifier = modifier,
        )

        else -> Box(
            modifier = modifier.background(
                androidx.compose.material3.MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
            ),
        )
    }
}
