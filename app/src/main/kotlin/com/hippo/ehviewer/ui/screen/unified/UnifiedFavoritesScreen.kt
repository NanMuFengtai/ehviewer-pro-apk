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
import com.ehviewer.core.database.model.GalleryEntity
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.client.keyToUrl
import com.hippo.ehviewer.ui.DrawerHandle
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.common.SourceFilterChips
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator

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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(id = com.ehviewer.core.i18n.R.string.favourite)) },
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
                    entries.isEmpty() -> UnifiedEmpty("还没有收藏，详情页点一下收藏就会出现在这里")
                    else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(entries, key = { "${it.site}:${it.gid}" }) { entity ->
                            val site = Sites.indexOf(entity.site)
                            UnifiedRow(
                                site = site,
                                title = entity.title ?: "(无标题)",
                                subtitle = if (entity.pages > 0) "${entity.pages}P" else "已收藏",
                                coverUrl = entity.thumbKey?.let(::keyToUrl),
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
