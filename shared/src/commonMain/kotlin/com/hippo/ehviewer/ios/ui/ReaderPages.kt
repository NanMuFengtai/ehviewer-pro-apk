package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.hippo.ehviewer.ios.net.IosLog
import com.hippo.ehviewer.ios.source.EhSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * E 站的阅读页要逐页请求才能拿到原图，而且站点对并发很敏感（一次太多会 509）。
 * 这里全局限两个并发，并且每次请求后停一下。
 */
private val ehGate = Semaphore(2)

/**
 * 一页图：E 站先解析阅读页，其余源直接给图片地址 + 请求头。
 *
 * 三条路由（本地文件 / E 站解析 / 直链）都走同一套错误态（[ReaderPageError]）：
 * 失败要说话、能重试，不再留一整屏黑当「加载中」。
 */
@Composable
fun ReaderPageView(
    page: PageRef,
    index: Int,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    onDecoded: (width: Int, height: Int) -> Unit = { _, _ -> },
) {
    when {
        // 本地优先：这本下完了，直接读盘，不联网
        page.localPath != null -> LocalPageImage(
            path = page.localPath,
            index = index,
            modifier = modifier,
            contentScale = contentScale,
            onDecoded = onDecoded,
        )

        page.isPageUrl -> EhPageImage(page.url, index, modifier, contentScale, onDecoded)

        else -> ReaderNetImage(
            url = page.url,
            headers = page.headers,
            index = index,
            modifier = modifier,
            contentScale = contentScale,
            onDecoded = onDecoded,
        )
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

/** E 站的页面地址，先解析出原图再显示。解析失败也走统一错误态。 */
@Composable
private fun EhPageImage(
    pageUrl: String,
    index: Int,
    modifier: Modifier,
    contentScale: ContentScale,
    onDecoded: (width: Int, height: Int) -> Unit,
) {
    var imageUrl by remember(pageUrl) { mutableStateOf<String?>(null) }
    var error by remember(pageUrl) { mutableStateOf<String?>(null) }
    var retry by remember(pageUrl) { mutableIntStateOf(0) }

    LaunchedEffect(pageUrl, retry) {
        error = null
        imageUrl = null
        ehGate.withPermit {
            runCatching { EhSource.readerPage(pageUrl) }
                .onSuccess { (src, _) ->
                    imageUrl = src
                    if (src == null) error = "这一页拿不到原图"
                }
                .onFailure {
                    error = it.message ?: it.toString()
                    IosLog.append("[reader] eh page $index resolve failed: ${it.message}")
                }
        }
        delay(260)
    }

    val src = imageUrl
    when {
        src != null -> ReaderNetImage(
            url = src,
            headers = emptyMap(),
            index = index,
            modifier = modifier,
            contentScale = contentScale,
            onDecoded = onDecoded,
        )

        error != null -> ReaderPageError(
            message = "第 ${index + 1} 页：$error",
            onRetry = { retry++ },
            modifier = modifier,
        )

        else -> Box(
            modifier = modifier.background(Color(0xFF1A1A1A)),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(color = Color(0xFF888888), modifier = Modifier.width(48.dp))
        }
    }
}
