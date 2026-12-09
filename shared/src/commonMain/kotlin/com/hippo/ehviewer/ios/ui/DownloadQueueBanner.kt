package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.ehviewer.core.download.QueueItemStatus
import com.hippo.ehviewer.ios.download.IosDownloadQueue

/**
 * 下载队列横幅（下载页用）：队列 N/M · 当前在跑哪本 · 完成/失败/排队 · 暂停/继续/取消/重试。
 *
 * 状态来自单例 [IosDownloadQueue]，所以从详情页回来、退到后台再回来，看到的都是同一份进度。
 * 队列空且没有失败项时整块不渲染，不占列表地方。
 */
@Composable
fun DownloadQueueBanner(modifier: Modifier = Modifier) {
    val queue = IosDownloadQueue.state.value
    if (!queue.active && queue.failed == 0) return

    ElevatedCard(shape = RoundedCornerShape(12.dp), modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    // 没在跑也没有处理过时显示已处理数，别显示 0/M
                    "队列 ${queue.displayIndex.coerceAtLeast(queue.processed)}/${queue.total}",
                    style = MaterialTheme.typography.titleSmall,
                )
                if (queue.paused) {
                    Text(
                        " · 已暂停",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
            val running = queue.running
            Text(
                when {
                    running != null -> "正在下载：${running.title.ifBlank { running.galleryId }}"
                    queue.paused -> "已暂停，点「继续」从断点接着下"
                    else -> "排队中"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
            Text(
                "完成 ${queue.done} · 失败 ${queue.failed} · 排队 ${queue.pending}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (queue.paused) {
                    TextButton(onClick = { IosDownloadQueue.resume() }) { Text("继续") }
                } else {
                    TextButton(enabled = queue.active, onClick = { IosDownloadQueue.pause() }) { Text("全部暂停") }
                }
                if (queue.failed > 0) {
                    TextButton(onClick = { IosDownloadQueue.retryFailed() }) { Text("重试失败 ${queue.failed}") }
                }
                TextButton(onClick = { IosDownloadQueue.cancel() }) { Text("取消队列") }
            }
            queue.items.filter { it.status == QueueItemStatus.FAILED }.take(3).forEach { failed ->
                Text(
                    "失败：${failed.title.ifBlank { failed.galleryId }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFD06060),
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 详情页下载区的**一行**队列状态。
 *
 * 详情页本来就窄，这里是「跨页面能看到」的最小实现：只有队列在跑或有失败项时才出现。
 */
@Composable
fun DownloadQueueLine(modifier: Modifier = Modifier) {
    val queue = IosDownloadQueue.state.value
    if (!queue.active && queue.failed == 0) return
    val running = queue.running
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "队列 ${queue.displayIndex.coerceAtLeast(queue.processed)}/${queue.total}" +
                when {
                    queue.paused -> " · 已暂停"
                    running != null -> " · ${running.title.ifBlank { running.galleryId }}"
                    else -> " · 排队中"
                },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        if (queue.paused) {
            TextButton(onClick = { IosDownloadQueue.resume() }) { Text("继续", style = MaterialTheme.typography.labelSmall) }
        } else if (queue.active) {
            TextButton(onClick = { IosDownloadQueue.pause() }) { Text("暂停", style = MaterialTheme.typography.labelSmall) }
        }
    }
}
