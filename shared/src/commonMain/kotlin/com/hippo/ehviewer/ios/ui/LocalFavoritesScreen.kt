package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hippo.ehviewer.ios.source.Site
import com.hippo.ehviewer.ios.store.LocalFavoritesStore

/**
 * 本地收藏页。
 *
 * 和 Android 的 FavoritesScreen 只对齐了「本地」这一半：Android 那个页面还带网络收藏夹的分栏，
 * iOS 这边网络收藏列表已经由各站的列表页在做（E/N/禁 的「收藏」导航项），
 * 所以这里单独放本地收藏，谁都能用（hitomi/绅漫 没有账号，只有这一份）。
 *
 * 数据只有站内隔离（`site` 由抽屉当前站点决定），和 Android 的本地收藏按站点隔离一致。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalFavoritesScreen(
    site: Site,
    onBack: () -> Unit,
    onOpen: (Site, Long, String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 清空之后要重新读；进出详情不会经过这个页面（是重建），所以一个 tick 就够
    var tick by remember { mutableIntStateOf(0) }
    val entries = remember(tick, site) { LocalFavoritesStore.all(site) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("本地收藏（${entries.size}）") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
                actions = {
                    if (entries.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                LocalFavoritesStore.clear(site)
                                tick += 1
                            },
                        ) { Text("清空") }
                    }
                },
            )
        },
    ) { padding ->
        if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("还没有本地收藏", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "在详情页点「收藏」就会出现在这里。本地收藏只存在这台设备上，不同步。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                items(entries, key = { "${it.site}-${it.id}" }) { e ->
                    val target = runCatching { Site.valueOf(e.site) }.getOrDefault(site)
                    ElevatedCard(
                        onClick = { onOpen(target, e.id, e.token, e.title) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column {
                            CoverImage(
                                url = e.thumb,
                                headers = e.headers,
                                contentScale = ContentScale.Crop,
                                contentDescription = e.title,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(0.67f)
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)),
                            )
                            Text(
                                text = e.title.ifBlank { "#${e.id}" },
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
