package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ehviewer.core.source.SourceId
import com.hippo.ehviewer.ios.download.CbzExporter
import com.hippo.ehviewer.ios.download.CbzShare
import com.hippo.ehviewer.ios.download.DownloadState
import com.hippo.ehviewer.ios.download.DownloadStore
import com.hippo.ehviewer.ios.download.IosDownloader
import com.hippo.ehviewer.ios.source.Site
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 下载页（iOS 版）。
 *
 * 五站共用、**按当前站点隔离**（和抽屉里的站点胶囊一致）：切换站点后只看到那个站的下载。
 * 和 Android 的下载页差得多的地方：
 * - E 站的下载 iOS 还不支持，所以这里通常只有 hitomi / 绅士漫画的条目；
 * - 没有多选、没有导出（等 M4 CBZ）；
 * - 没有通知/前台服务，所以显式写「离开 App 会暂停」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    site: Site,
    onBack: () -> Unit,
    onOpen: (Site, Long, String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var tick by remember { mutableIntStateOf(0) }
    // 每秒刷新一次列表里的状态/进度（条目不多，轮询足够）
    LaunchedEffect(site) {
        while (true) {
            tick++
            delay(1_000)
        }
    }
    // 打开页面先校正一次：显示「下载中」但引擎没在跑（被系统挂起/杀过）→ 改「已暂停」
    LaunchedEffect(Unit) {
        DownloadStore.repairCompleted()
        DownloadStore.reconcileRunning(IosDownloader.isRunning())
    }
    val entries = remember(tick, site) { DownloadStore.all(site) }
    val scope = rememberCoroutineScope()
    // 每本的导出结果文案（key = site:gid）：成功了显示「已导出 N 页 / X MB」
    var exportNotes by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var exporting by remember { mutableStateOf<String?>(null) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("下载（${entries.size}）") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
            )
        },
    ) { padding ->
        if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("这个站点还没有下载", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "在详情页点「下载」就会出现在这里。iOS 只在前台下载，离开 App 会暂停、回来自动继续。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
            ) {
                items(entries, key = { "${it.site.name}-${it.galleryId}" }) { entry ->
                    val ui = rememberDownloadUiState(entry.site, entry.galleryId)
                    // 完成态文案对齐 Android：「2 話 · 24P」；页数取磁盘实际（删过话就变小）。
                    // 只在完成态算，避免下载中每 500ms 扫一次目录。
                    val chapterPages = if (ui.state == DownloadState.FINISHED) {
                        remember(ui.done, ui.total) {
                            DownloadStore.chapterPageCounts(entry.site, entry.galleryId)
                        }
                    } else {
                        emptyMap()
                    }
                    ElevatedCard(
                        onClick = {
                            onOpen(
                                entry.site,
                                entry.galleryId.toLongOrNull() ?: 0L,
                                entry.galleryId,
                                entry.title,
                            )
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                entry.title.ifBlank { "#${entry.galleryId}" },
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 2,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = when {
                                        ui.state == DownloadState.FINISHED && chapterPages.isNotEmpty() -> {
                                            // 有 chapterId 的清单就算「话」（单话本也显示 `1 話 · 12P`），
                                            // 没有 chapterId 的单话源（hitomi/绅漫）才只显示页数
                                            "${chapterPages.size} 話 · ${chapterPages.values.sum()}P"
                                        }

                                        ui.total > 0 -> "${ui.state.label} ${ui.done}/${ui.total}"
                                        else -> ui.state.label
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    "${ui.fraction.asPercent()}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            DownloadProgressBar(ui.fraction)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                val sourceId = entry.site.toSourceIdOrNull()
                                when (ui.state) {
                                    DownloadState.NONE, DownloadState.ERROR -> if (sourceId != null) {
                                        Button(
                                            onClick = {
                                                IosDownloader.start(entry.site, sourceId, entry.galleryId)
                                            },
                                        ) { Text(if (ui.state == DownloadState.ERROR) "重试" else "下载") }
                                    }

                                    DownloadState.WAIT, DownloadState.DOWNLOADING -> OutlinedButton(
                                        onClick = { IosDownloader.pause() },
                                    ) { Text("暂停") }

                                    DownloadState.PAUSED -> if (sourceId != null) {
                                        Button(
                                            onClick = {
                                                IosDownloader.resume(entry.site, sourceId, entry.galleryId)
                                            },
                                        ) { Text("继续") }
                                    }

                                    DownloadState.FINISHED -> Unit
                                }
                                if (ui.state == DownloadState.FINISHED) {
                                    val key = "${entry.site.name}:${entry.galleryId}"
                                    val busy = exporting == key
                                    TextButton(
                                        enabled = !busy,
                                        onClick = {
                                            exporting = key
                                            scope.launch {
                                                runCatching {
                                                    CbzExporter.export(
                                                        site = entry.site,
                                                        galleryId = entry.galleryId,
                                                        sourceId = entry.site.toSourceIdOrNull(),
                                                    )
                                                }.onSuccess { result ->
                                                    val note = "已导出 ${result.totalPages} 页 / " +
                                                        formatBytes(result.totalBytes)
                                                    exportNotes = exportNotes + (key to note)
                                                    // 导出完直接弹系统分享，省一步（文件在下载目录里，不挪去 Caches）
                                                    result.files.firstOrNull()?.path?.let { CbzShare.present(it) }
                                                }.onFailure { error ->
                                                    exportNotes = exportNotes + (
                                                        key to "导出失败：${error.message ?: error::class.simpleName}"
                                                        )
                                                }
                                                exporting = null
                                                tick++
                                            }
                                        },
                                    ) { Text(if (busy) "导出中…" else "导出 CBZ") }
                                }
                                TextButton(
                                    onClick = {
                                        IosDownloader.pause()
                                        DownloadStore.remove(entry.site, entry.galleryId)
                                        tick++
                                    },
                                ) { Text("删除") }
                            }
                            exportNotes["${entry.site.name}:${entry.galleryId}"]?.let { note ->
                                Text(
                                    note,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                item {
                    Text(
                        "离开 App 会暂停，回来自动继续。iOS 没有后台下载（系统限制），这是当前能做到的。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

/** 只有 core 的源能下载（E 站走 H@H/ptoken，iOS 未接）。 */
private fun Site.toSourceIdOrNull(): SourceId? = when (this) {
    Site.HITOMI -> SourceId.HITOMI
    Site.HTMANGA -> SourceId.HTMANGA
    // 哔咔有多话下载：planOf 会逐话取页，目录由 ChapterLayout 补零
    Site.PICACG -> SourceId.PICACG
    else -> null
}

private fun Float.asPercent(): String = "${(this * 100).toInt()}%"

/** 人类可读的文件大小。 */
private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_048_576L -> "${bytes / 1_048_576L} MB"
    bytes >= 1024L -> "${bytes / 1024L} KB"
    else -> "$bytes B"
}
