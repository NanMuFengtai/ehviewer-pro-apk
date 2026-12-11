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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.client.keyToUrl
import com.hippo.ehviewer.history.UnifiedHistory
import com.hippo.ehviewer.history.UnifiedHistoryEntry
import com.hippo.ehviewer.ui.DrawerHandle
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.common.SourceFilterChips
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator

/**
 * 合并历史：六源的阅读记录合成一张列表，每行带源标记，可按源筛。
 *
 * 数据来自 `UnifiedHistory`（只读聚合，各源仍读自己那份存储）。
 */
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.UnifiedHistoryScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    DrawerHandle(true)
    var selected by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var entries by remember { mutableStateOf<List<UnifiedHistoryEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selected) {
        loading = true
        error = null
        runCatching {
            UnifiedHistory.recent(
                offset = 0,
                limit = 300,
                sources = selected.map { Sites.keyOf(it) }.toSet().ifEmpty { null },
            )
        }.onSuccess { entries = it }
            .onFailure { error = it.message ?: "读取历史失败" }
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(id = com.ehviewer.core.i18n.R.string.history)) },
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
                    entries.isEmpty() -> UnifiedEmpty("还没有阅读记录")
                    else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(entries, key = { it.key }) { entry ->
                            UnifiedRow(
                                site = entry.siteIndex,
                                title = entry.title,
                                subtitle = buildString {
                                    if (entry.total > 0) {
                                        append("第 ")
                                        append((entry.page + 1).coerceAtMost(entry.total))
                                        append("/")
                                        append(entry.total)
                                        append(" 页")
                                    } else {
                                        append("未记录进度")
                                    }
                                    humanTime(entry.updatedAt).takeIf { it.isNotBlank() }?.let {
                                        append(" · ")
                                        append(it)
                                    }
                                },
                                coverUrl = entry.coverUrl ?: entry.thumbKey?.let(::keyToUrl),
                                onClick = {
                                    navigator.openUnifiedDetail(
                                        site = entry.siteIndex,
                                        galleryId = entry.galleryId,
                                        gid = entry.gid,
                                        token = entry.token,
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
