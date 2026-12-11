package com.hippo.ehviewer.ui.screen.unified

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.GalleryEntity
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.client.keyToUrl
import com.hippo.ehviewer.favorites.FavoriteSync
import com.hippo.ehviewer.ui.DrawerHandle
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.common.SourceFilterChips
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.launch

/**
 * 合并收藏：六个源在本机的收藏合成一张列表。
 *
 * 数据是**本地镜像**（`LOCAL_FAVORITES`）：详情页点收藏会双写（站内 + 本地），
 * 所以这里列出来的就是「我收藏过的」，即使某个站的账号掉了也还在。
 */
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.UnifiedFavoritesScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    DrawerHandle(true)
    var selected by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var entries by remember { mutableStateOf<List<GalleryEntity>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var syncing by remember { mutableStateOf(false) }
    var syncMessage by remember { mutableStateOf<String?>(null) }
    var pendingRemove by remember { mutableStateOf<GalleryEntity?>(null) }
    val scope = rememberCoroutineScope()

    // 同步站内收藏 → 本地镜像：老账号的收藏在服务器上，不拉一遍合并页就是空的
    fun syncNow() {
        if (syncing) return
        syncing = true
        syncMessage = null
        scope.launch {
            val result = runCatching { FavoriteSync.syncAll() }
            syncing = false
            result.onSuccess { r ->
                syncMessage = if (r.imported == 0) {
                    "没有可同步的收藏（未登录或站内为空）"
                } else {
                    "已同步 ${r.imported} 本" + if (r.failedSources.isEmpty()) "" else "（${r.failedSources.joinToString("/")} 失败）"
                }
            }.onFailure { syncMessage = "同步失败：${it.message}" }
            // 同步完重新读一遍本地镜像
            runCatching { EhDB.localFavoritesAll() }.onSuccess { all ->
                entries = if (selected.isEmpty()) {
                    all
                } else {
                    val keys = selected.map { Sites.keyOf(it) }.toSet()
                    all.filter { it.site in keys }
                }
            }
        }
    }

    fun removeFavorite(entity: GalleryEntity) {
        scope.launch {
            val source = Sites.keyOf(Sites.indexOf(entity.site))
            val site = Sites.indexOf(entity.site)
            val result = runCatching {
                val favorites = com.hippo.ehviewer.favorites.SourceFavoritesRegistry.of(source)
                    ?: throw IllegalStateException("这个源不支持取消收藏")
                val extra = entity.gidText ?: entity.token.takeIf { it.isNotBlank() }
                if (!favorites.remove(entity.gid, extra)) {
                    throw IllegalStateException("站点没有把收藏取消掉")
                }
                EhDB.unmirrorLocalFavorite(entity.site, entity.gid)
            }
            result.onSuccess {
                syncMessage = "已取消收藏：${entity.title ?: ""}"
                runCatching { EhDB.localFavoritesAll() }.onSuccess { all ->
                    entries = if (selected.isEmpty()) {
                        all
                    } else {
                        val keys = selected.map { Sites.keyOf(it) }.toSet()
                        all.filter { it.site in keys }
                    }
                }
            }.onFailure {
                syncMessage = "取消收藏失败：${it.message}"
                com.hippo.ehviewer.util.AppLog.w("UnifiedFavorites", "remove failed site=$site", it)
            }
        }
    }

    LaunchedEffect(selected) {
        loading = true
        error = null
        runCatching { EhDB.localFavoritesAll() }
            .onSuccess { all ->
                entries = if (selected.isEmpty()) {
                    all
                } else {
                    val keys = selected.map { Sites.keyOf(it) }.toSet()
                    all.filter { it.site in keys }
                }
            }
            .onFailure { error = it.message ?: "读取收藏失败" }
        loading = false
    }

    pendingRemove?.let { target ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingRemove = null },
            title = { Text("取消收藏？") },
            text = { Text(target.title ?: "") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    pendingRemove = null
                    removeFavorite(target)
                }) { Text("取消收藏") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { pendingRemove = null }) { Text("留着") }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(id = com.ehviewer.core.i18n.R.string.all_favourites)) },
                navigationIcon = { NavigationIcon() },
                actions = {
                    if (syncing) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = ::syncNow) {
                            Icon(Icons.Default.Refresh, contentDescription = "同步站内收藏")
                        }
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
            if (entries.isNotEmpty()) {
                syncMessage?.let {
                    Text(
                        text = it,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    loading -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    error != null -> Text(
                        text = error!!,
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        color = MaterialTheme.colorScheme.error,
                    )
                    entries.isEmpty() -> Column(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = "还没有收藏。新收藏会自动存一份在本机；以前的站内收藏点下面同步一次。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(onClick = ::syncNow, enabled = !syncing) {
                            Text(if (syncing) "同步中…" else "从各站同步收藏")
                        }
                        syncMessage?.let {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(text = it, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(entries, key = { "${it.site}:${it.gid}" }) { entity ->
                            val site = Sites.indexOf(entity.site)
                            UnifiedRow(
                                site = site,
                                title = entity.title ?: "(无标题)",
                                subtitle = if (entity.pages > 0) "${entity.pages}P" else "已收藏",
                                coverUrl = entity.thumbKey?.let(::keyToUrl),
                                onLongClick = { pendingRemove = entity },
                                onClick = {
                                    navigator.openUnifiedDetail(
                                        site = site,
                                        galleryId = entity.gidText ?: entity.token.takeIf { it.isNotBlank() }
                                            ?: entity.gid.toString(),
                                        gid = entity.gid,
                                        token = entity.token.takeIf { it.isNotBlank() },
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
