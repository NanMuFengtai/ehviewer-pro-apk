package com.hippo.ehviewer.ui.screen.unified

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.download.UnifiedDownloadEntry
import com.hippo.ehviewer.download.UnifiedDownloads
import com.hippo.ehviewer.ui.DrawerHandle
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.common.SourceFilterChips
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator

/**
 * 合并下载：五源的下载记录合成一张列表，每行带源标记与完成度，可按源筛。
 *
 * 数据来自 `UnifiedDownloads`（只读聚合，扫盘算现值，不碰下载器）。
 */
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.UnifiedDownloadsScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    DrawerHandle(true)
    var selected by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var entries by remember { mutableStateOf<List<UnifiedDownloadEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selected) {
        loading = true
        error = null
        runCatching {
            UnifiedDownloads.all(sources = selected.map { Sites.keyOf(it) }.toSet().ifEmpty { null })
        }.onSuccess { entries = it }
            .onFailure { error = it.message ?: "读取下载清单失败" }
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = "下载") },
                navigationIcon = { NavigationIcon() },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            SourceFilterChips(
                selected = selected,
                onToggle = { site ->
                    selected = if (site in selected) selected - site else selected + site
                },
                onClear = { selected = emptySet() },
            )
            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    loading -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    error != null -> Text(
                        text = error!!,
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        color = MaterialTheme.colorScheme.error,
                    )
                    entries.isEmpty() -> UnifiedEmpty("还没有下载任何东西")
                    else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(entries, key = { it.key }) { entry ->
                            UnifiedRow(
                                site = entry.siteIndex,
                                title = entry.title,
                                subtitle = downloadSubtitle(entry),
                                coverUrl = null,
                                onClick = {
                                    navigator.openUnifiedDetail(
                                        site = entry.siteIndex,
                                        galleryId = entry.galleryId,
                                        gid = entry.gid,
                                        token = null,
                                    )
                                },
                            )
                            UnifiedRowDivider()
                        }
                    }
                }
            }
        }
    }
}

/** 次行：状态 · 体积（规范 §2.4），别把进度和体积混在一行说不清。 */
private fun downloadSubtitle(entry: UnifiedDownloadEntry): String = buildString {
    append(
        when (entry.state) {
            3 -> "已下载"
            2 -> "下载中"
            1 -> "等待中"
            4 -> "失败"
            else -> if (entry.totalPages > 0 && entry.downloadedPages >= entry.totalPages) "已下载" else "未开始"
        },
    )
    if (entry.totalPages > 0) {
        append(" ")
        append(entry.downloadedPages)
        append("/")
        append(entry.totalPages)
    }
    if (entry.onDiskSizeBytes > 0) {
        append(" · ")
        append(formatBytes(entry.onDiskSizeBytes))
    }
    humanTime(entry.addedAt).takeIf { it.isNotBlank() }?.let {
        append(" · ")
        append(it)
    }
}

private fun formatBytes(bytes: Long): String {
    val mb = bytes / 1024.0 / 1024.0
    return if (mb >= 1) String.format(java.util.Locale.US, "%.1f MB", mb) else "${bytes / 1024} KB"
}
