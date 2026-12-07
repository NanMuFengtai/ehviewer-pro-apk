package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.hippo.ehviewer.ios.source.EhSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * E 站的阅读页要逐页请求才能拿到原图，而且站点对并发很敏感（一次太多会 509）。
 * 这里全局限两个并发，并且每次请求后停一下。
 */
private val ehGate = Semaphore(2)

/** 一页图：E 站先解析阅读页，其余源直接给图片地址 + 请求头。 */
@Composable
fun ReaderPageView(
    page: PageRef,
    index: Int,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
) {
    when {
        // 本地优先：这本下完了，直接读盘，不联网
        page.localPath != null -> LocalPageImage(page.localPath, index, modifier, contentScale)
        page.isPageUrl -> EhPageImage(page.url, index, modifier, contentScale)
        else -> HeaderImage(
            url = page.url,
            headers = page.headers,
            contentDescription = "第 ${index + 1} 页",
            contentScale = contentScale,
            modifier = modifier,
        )
    }
}

/**
 * 下载目录里的本地页。
 *
 * 读字节交给 Coil 解码（和封面缓存同一条路），先读进内存再显示：
 * 单页一般 0.5–3 MB（webp/jpg），双页模式同时两页，短时间内存压力可接受；
 * 以后要给 Coil 写一个「直接读文件」的 Fetcher 再省一次拷贝。
 */
@Composable
private fun LocalPageImage(
    path: String,
    index: Int,
    modifier: Modifier,
    contentScale: ContentScale,
) {
    // 预取命中：图已经解码好了，直接画，省掉读盘 + 解码。
    // remember(path) 保证只取一次（重组不会把缓存里的图取第二次）。
    val prefetched = remember(path) { NextChapterPrefetch.take(path) }
    var bytes by remember(path) { mutableStateOf<ByteArray?>(null) }
    var error by remember(path) { mutableStateOf<String?>(null) }

    LaunchedEffect(path) {
        ReaderPerf.pageComposed(index)
        if (prefetched != null) {
            ReaderPerf.pageReady(index, prefetched = true)
            return@LaunchedEffect
        }
        runCatching { FileSystem.SYSTEM.read(path.toPath()) { readByteArray() } }
            .onSuccess { bytes = it }
            .onFailure { error = "本地文件读不出来：${it.message}" }
    }

    val data = bytes
    Box(modifier = modifier.background(Color(0xFF1A1A1A)), contentAlignment = Alignment.Center) {
        when {
            prefetched != null -> Image(
                bitmap = prefetched,
                contentDescription = "第 ${index + 1} 页（预取）",
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )

            data != null -> AsyncImage(
                model = data,
                contentDescription = "第 ${index + 1} 页（本地）",
                contentScale = contentScale,
                // 解码完成才算「能画」，这就是 Android 那边 Ready 的口径
                onSuccess = { ReaderPerf.pageReady(index, prefetched = false) },
                modifier = Modifier.fillMaxSize(),
            )

            error != null -> Text(
                error!!,
                color = Color(0xFFB0B0B0),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(16.dp),
            )

            else -> CircularProgressIndicator()
        }
    }
}

/** 纵向连续滚动里的一页：按原始宽高占位，整幅宽度。 */
@Composable
fun ReaderPageColumn(page: PageRef, index: Int) {
    val ratio = if (page.width > 0 && page.height > 0) {
        page.width.toFloat() / page.height
    } else {
        0.7f
    }
    Box(modifier = Modifier.fillMaxWidth().background(Color(0xFF1A1A1A))) {
        ReaderPageView(
            page = page,
            index = index,
            contentScale = ContentScale.FillWidth,
            modifier = Modifier.fillMaxWidth().aspectRatio(ratio),
        )
    }
}

/** E 站的页面地址，先解析出原图再显示。 */
@Composable
private fun EhPageImage(
    pageUrl: String,
    index: Int,
    modifier: Modifier,
    contentScale: ContentScale,
) {
    var imageUrl by remember(pageUrl) { mutableStateOf<String?>(null) }
    var error by remember(pageUrl) { mutableStateOf<String?>(null) }

    LaunchedEffect(pageUrl) {
        error = null
        ehGate.withPermit {
            runCatching { EhSource.readerPage(pageUrl) }
                .onSuccess { (src, _) ->
                    imageUrl = src
                    if (src == null) error = "这一页拿不到原图"
                }
                .onFailure { error = it.message ?: it.toString() }
        }
        delay(260)
    }

    Box(modifier = modifier.background(Color(0xFF1A1A1A)), contentAlignment = Alignment.Center) {
        when {
            imageUrl != null -> HeaderImage(
                url = imageUrl.orEmpty(),
                contentDescription = "第 ${index + 1} 页",
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )

            error != null -> Text(
                text = "第 ${index + 1} 页: $error",
                color = Color(0xFF8A8A8A),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(16.dp),
            )

            else -> CircularProgressIndicator(
                color = Color(0xFF888888),
                modifier = Modifier.width(48.dp),
            )
        }
    }
}
