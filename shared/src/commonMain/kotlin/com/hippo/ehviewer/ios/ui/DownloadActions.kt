package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.ehviewer.core.source.SourceId
import com.hippo.ehviewer.ios.download.DownloadState
import com.hippo.ehviewer.ios.download.DownloadStore
import com.hippo.ehviewer.ios.download.IosDownloader
import com.hippo.ehviewer.ios.source.Site
import kotlinx.coroutines.delay

/**
 * 细进度条：自己画一个 4dp 的圆角条。
 *
 * 不用 `LinearProgressIndicator` 是因为它在这套 M3 版本里 `progress` 从 Float 改成了 lambda，
 * 两种写法在不同版本上会编不过；一个下载进度条不值得赌版本。
 */
@Composable
fun DownloadProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}
data class DownloadUiState(
    val state: DownloadState,
    val done: Int,
    val total: Int,
) {
    /** 进度 0..1；总页数未知时按 0 算（别让进度条乱跳）。 */
    val fraction: Float
        get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/**
 * 每 500ms 读一次 Prefs 里的下载状态。
 *
 * 为什么轮询而不是 Flow：状态存在 [Prefs]（iOS 不碰 Room），读一次就是一次字符串取值，
 * 断点只有一个下载任务，500ms 的代价可以忽略；换成 Flow 要把 Prefs 包一层观察者，
 * 为一个进度条不值当。
 */
@Composable
fun rememberDownloadUiState(site: Site, galleryId: String): DownloadUiState {
    var state by remember(site, galleryId) { mutableStateOf(DownloadStore.stateOf(site, galleryId)) }
    var progress by remember(site, galleryId) { mutableStateOf(DownloadStore.progressOf(site, galleryId)) }
    LaunchedEffect(site, galleryId) {
        while (true) {
            state = DownloadStore.stateOf(site, galleryId)
            progress = DownloadStore.progressOf(site, galleryId)
            delay(500)
        }
    }
    return DownloadUiState(state = state, done = progress.first, total = progress.second)
}

/**
 * 每一话的下载状态：章节 id → 已下载页数（没下完就没有这一项）。
 *
 * 和 [rememberDownloadUiState] 同一个取舍：每 500ms 读一次磁盘清单，断点只有一个任务，
 * 轮询的代价可以忽略。删话/下单话后不用手动通知，下一轮就读到新值。
 */
@Composable
fun rememberChapterDownloadStates(site: Site, galleryId: String): Map<String, Int> {
    var states by remember(site, galleryId) {
        mutableStateOf(DownloadStore.chapterPageCounts(site, galleryId))
    }
    LaunchedEffect(site, galleryId) {
        while (true) {
            states = DownloadStore.chapterPageCounts(site, galleryId)
            delay(500)
        }
    }
    return states
}

/**
 * 详情页的下载动作区：下载 / 暂停 / 继续 / 删除 + 进度。
 *
 * 只给 core 的源用（hitomi / 绅士漫画）：E 站要 H@H 和 ptoken，iOS 走的是另一条链路，本批不支持；
 * 禁漫/nhentai 还没接取页器。
 */
@Composable
fun DownloadActionBar(
    sourceId: SourceId,
    site: Site,
    galleryId: String,
    title: String,
    modifier: Modifier = Modifier,
) {
    val ui = rememberDownloadUiState(site, galleryId)

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (ui.state) {
                DownloadState.NONE, DownloadState.ERROR -> Button(
                    onClick = {
                        IosDownloader.start(
                            site = site,
                            sourceId = sourceId,
                            galleryId = galleryId,
                            onEnd = { },
                        )
                    },
                ) { Text(if (ui.state == DownloadState.ERROR) "重试下载" else "下载") }

                DownloadState.WAIT, DownloadState.DOWNLOADING -> OutlinedButton(
                    onClick = { IosDownloader.pause() },
                ) { Text("暂停") }

                DownloadState.PAUSED -> Button(
                    onClick = {
                        IosDownloader.resume(site = site, sourceId = sourceId, galleryId = galleryId)
                    },
                ) { Text("继续") }

                DownloadState.FINISHED -> OutlinedButton(
                    onClick = { DownloadStore.remove(site, galleryId) },
                ) { Text("删除下载") }
            }

            // 进度文案：下载中/暂停显示 x/y，完成显示总页数
            val text = when {
                ui.state == DownloadState.FINISHED -> "已下载 ${ui.total} 页"
                ui.total > 0 -> "${ui.state.label} ${ui.done}/${ui.total}"
                else -> ui.state.label
            }
            Text(text, style = MaterialTheme.typography.labelMedium)
        }

        if (ui.state == DownloadState.DOWNLOADING || ui.state == DownloadState.PAUSED) {
            DownloadProgressBar(ui.fraction)
        }
        if (ui.state == DownloadState.DOWNLOADING) {
            Text(
                "离开 App 会暂停，回来自动继续",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // 队列状态（跨页面）：详情页也能看到「队列 2/3 · 正在下载 …」，不用回下载页确认
        DownloadQueueLine()
    }
}
