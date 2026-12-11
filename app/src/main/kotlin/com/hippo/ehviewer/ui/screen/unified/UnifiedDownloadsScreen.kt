package com.hippo.ehviewer.ui.screen.unified

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.ehviewer.core.database.model.DownloadInfo
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.download.UnifiedDownloadEntry
import com.hippo.ehviewer.download.UnifiedDownloads
import com.hippo.ehviewer.ui.DrawerHandle
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.common.SourceFilterChips
import com.hippo.ehviewer.ui.destinations.DownloadsScreenDestination
import com.hippo.ehviewer.ui.destinations.NhentaiDownloadsScreenDestination
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import com.ramcosta.composedestinations.spec.Direction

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

    // 每次回到前台重读：下载是在别的页面发起的，不刷新会一直显示旧清单
    var refreshToken by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        refreshToken++
        onPauseOrDispose { }
    }

    LaunchedEffect(selected, refreshToken) {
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
                title = { Text(text = stringResource(id = com.ehviewer.core.i18n.R.string.downloads)) },
                navigationIcon = { NavigationIcon() },
                actions = {
                    // 合并页只负责「看」，真正的管理（暂停/重试/删）还在各源自己的下载页：
                    // 按当前筛选跳到对应的管理页，全部时进共享下载页（E/哔咔/hitomi/绅士都归它）。
                    IconButton(onClick = { navigator.navigate(manageDestination(selected)) }) {
                        Icon(Icons.Default.Settings, contentDescription = "下载管理")
                    }
                },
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
                                progress = entry.progress.takeIf { entry.state != DownloadInfo.STATE_FINISH && entry.totalPages > 0 },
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

/** 「下载管理」跳到哪个页面：按当前筛选的源决定，全部就用共享下载页。 */
private fun manageDestination(selected: Set<Int>): Direction = when {
    selected.size != 1 -> DownloadsScreenDestination
    Sites.NHENTAI in selected -> NhentaiDownloadsScreenDestination
    else -> DownloadsScreenDestination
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
