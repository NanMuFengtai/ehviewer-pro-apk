package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ErrorResult
import com.ehviewer.core.reader.DecodedImage
import com.ehviewer.core.reader.ErrorText
import com.hippo.ehviewer.ios.net.IosLog
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * 阅读页的错误态：**黑底 + 浅色字 + 重试**。
 *
 * 这条是 iOS 原来最像「白屏」的地方：`AsyncImage` 解码失败什么也不画、也不报错，
 * 用户看到的就是一整屏纯黑/纯色，还以为没加载完。现在所有失败路径都要落到这里。
 *
 * 底色固定深色（阅读器本来就是深色容器），字用 #DDD，不用主题色——
 * 浅色主题下 MaterialTheme 的 onSurface 是深色，落在深底上会看不见。
 */
@Composable
fun ReaderPageError(
    message: String,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxSize().background(Color(0xFF1A1A1A)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(24.dp),
        ) {
            Text(
                message,
                color = Color(0xFFDDDDDD),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
            Text(
                "这一页可以重试，或者回列表重新下载",
                color = Color(0xFF9A9A9A),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
            onRetry?.let { retry ->
                TextButton(onClick = retry) { Text("重试") }
            }
        }
    }
}

/**
 * 阅读器的网络页：带请求头 + **失败可读、可重试**。
 *
 * 和 [HeaderImage] 的区别只有一处：那个是给封面用的，失败留空可以接受（列表里少一张缩略图）；
 * 阅读器整屏就这一张图，失败必须说出来。
 */
@Composable
internal fun ReaderNetImage(
    url: String,
    headers: Map<String, String>,
    index: Int,
    modifier: Modifier,
    contentScale: ContentScale,
    onDecoded: (width: Int, height: Int) -> Unit = { _, _ -> },
) {
    var failed by remember(url) { mutableStateOf<String?>(null) }
    var tiny by remember(url) { mutableStateOf<String?>(null) }
    var retry by remember(url) { mutableIntStateOf(0) }
    val context = LocalPlatformContext.current

    val message = failed ?: tiny
    if (message != null) {
        ReaderPageError(message = message, onRetry = {
            failed = null
            tiny = null
            retry++
        }, modifier = modifier)
        return
    }

    key(url, retry) {
        AsyncImage(
            model = headerImageRequest(context, url, headers),
            contentDescription = "第 ${index + 1} 页",
            contentScale = contentScale,
            onSuccess = { state ->
                val size = state.painter.intrinsicSize
                val w = size.width.toInt()
                val h = size.height.toInt()
                if (!DecodedImage.isUsable(w, h)) {
                    // 截断图常见退化：解得出但尺寸荒谬，不能当成功
                    tiny = "第 ${index + 1} 页解码异常（${w}×$h）"
                    IosLog.append("[reader] net page $index unusable ${w}x$h")
                } else {
                    onDecoded(w, h)
                }
            },
            onError = { state ->
                val reason = ErrorText.short((state.result as? ErrorResult)?.throwable?.message, "网络错误")
                failed = "第 ${index + 1} 页加载失败：$reason"
                IosLog.append("[reader] net page $index failed: $reason")
            },
            modifier = modifier,
        )
    }
}

/**
 * 下载目录里的一页：读盘 → 解码 → 画。
 *
 * 三重失败各有各的话：
 * - 读不出来（文件被删/权限）→ 「本地文件读不出来」；
 * - 解不出来（坏图）→ 「解码失败」；
 * - 解出来但尺寸荒谬（1×1 / 0 宽）→ 「解码异常 WxH」。
 * 三条都带重试，重试会绕过 Coil 缓存重新请求一次。
 */
@Composable
internal fun LocalPageImage(
    path: String,
    index: Int,
    modifier: Modifier,
    contentScale: ContentScale,
    onDecoded: (width: Int, height: Int) -> Unit = { _, _ -> },
) {
    // 预取命中：图已经解码好了，直接画，省掉读盘 + 解码。
    val prefetched = remember(path) { NextChapterPrefetch.take(path) }
    var bytes by remember(path) { mutableStateOf<ByteArray?>(null) }
    var readError by remember(path) { mutableStateOf<String?>(null) }
    var decodeError by remember(path) { mutableStateOf<String?>(null) }
    var retry by remember(path) { mutableIntStateOf(0) }

    LaunchedEffect(path, retry) {
        ReaderPerf.pageComposed(index)
        if (prefetched != null) {
            ReaderPerf.pageReady(index, prefetched = true)
            onDecoded(prefetched.width, prefetched.height)
            return@LaunchedEffect
        }
        bytes = null
        readError = null
        decodeError = null
        runCatching { FileSystem.SYSTEM.read(path.toPath()) { readByteArray() } }
            .onSuccess { bytes = it }
            .onFailure {
                readError = "第 ${index + 1} 页本地文件读不出来"
                IosLog.append("[reader] local read failed ${path.substringAfterLast('/')}: ${it.message}")
            }
    }

    val data = bytes
    Box(modifier = modifier.background(Color(0xFF1A1A1A)), contentAlignment = Alignment.Center) {
        when {
            readError != null -> ReaderPageError(
                message = readError!!,
                onRetry = { retry++ },
                modifier = Modifier.fillMaxSize(),
            )

            decodeError != null -> ReaderPageError(
                message = decodeError!!,
                onRetry = { decodeError = null; retry++ },
                modifier = Modifier.fillMaxSize(),
            )

            prefetched != null -> androidx.compose.foundation.Image(
                bitmap = prefetched,
                contentDescription = "第 ${index + 1} 页（预取）",
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )

            data != null -> key(path, retry) {
                AsyncImage(
                    model = data,
                    contentDescription = "第 ${index + 1} 页（本地）",
                    contentScale = contentScale,
                    // 解码完成才算「能画」，这就是 Android 那边 Ready 的口径
                    onSuccess = { state ->
                        val size = state.painter.intrinsicSize
                        val w = size.width.toInt()
                        val h = size.height.toInt()
                        if (!DecodedImage.isUsable(w, h)) {
                            decodeError = "第 ${index + 1} 页解码异常（${w}×$h）"
                            IosLog.append("[reader] local page $index unusable from $path: ${w}x$h")
                        } else {
                            ReaderPerf.pageReady(index, prefetched = false)
                            onDecoded(w, h)
                        }
                    },
                    onError = { state ->
                        val reason = ErrorText.short((state.result as? ErrorResult)?.throwable?.message)
                        decodeError = "第 ${index + 1} 页解码失败（$reason）"
                        IosLog.append(
                            "[reader] local page $index decode failed " +
                                "${path.substringAfterLast('/')}: $reason",
                        )
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            else -> CircularProgressIndicator(color = Color(0xFF888888), modifier = Modifier.size(40.dp))
        }
    }
}
