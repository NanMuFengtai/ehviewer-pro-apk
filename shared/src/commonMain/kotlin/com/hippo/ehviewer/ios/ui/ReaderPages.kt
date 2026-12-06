package com.hippo.ehviewer.ios.ui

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
import com.hippo.ehviewer.ios.source.EhSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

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
    if (page.isPageUrl) {
        EhPageImage(page.url, index, modifier, contentScale)
    } else {
        HeaderImage(
            url = page.url,
            headers = page.headers,
            contentDescription = "第 ${index + 1} 页",
            contentScale = contentScale,
            modifier = modifier,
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
