package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ehviewer.core.source.SourceException
import com.hippo.ehviewer.ios.net.IosLog
import com.hippo.ehviewer.ios.source.IosPicacg
import com.hippo.ehviewer.ios.source.ListEntry
import com.hippo.ehviewer.ios.source.Site
import com.hippo.ehviewer.ios.source.toListEntry
import com.hippo.ehviewer.ios.source.userMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 哔咔的网络收藏列表（抽屉里「网络收藏」那一项）。
 *
 * 判据和 Android 一致：分页（`users/favorites?page=N`，0 基页号）、空态、失败给重试、
 * 取消收藏后返回列表要刷新。列表**只显示真收藏过的**——core 的假数据也是按收藏集合过滤的，
 * 不然「取消完还在列表里」这种假绿验不出来。
 *
 * 刷新靠「重新组合就重拉」：从详情返回时这个页面是重新进入组合的（`LaunchedEffect(Unit)`），
 * 不需要额外的刷新令牌。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PicacgFavoritesScreen(
    onBack: () -> Unit,
    onOpenDetail: (Site, Long, String, String) -> Unit,
    /** 冒烟专用：列表出来 N 毫秒后自动打开第一项（验「取消收藏后返回刷新」）。 */
    smokeOpenFirstAfterMs: Long? = null,
    modifier: Modifier = Modifier,
) {
    val entries = remember { mutableStateListOf<ListEntry>() }
    var page by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var loadedOnce by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    suspend fun load(target: Int) {
        if (loading) return
        loading = true
        error = null
        runCatching { IosPicacg.favorites(target) }
            .onSuccess { result ->
                val fresh = result.galleries.map { it.toListEntry() }
                if (target == 0) entries.clear()
                entries.addAll(fresh)
                page = target
                hasMore = result.hasMore
                loadedOnce = true
                IosLog.append(
                    "[fav] list page=$target got=${fresh.size} total=${entries.size} hasMore=$hasMore",
                )
            }
            .onFailure { e ->
                error = (e as? SourceException)?.userMessage() ?: (e.message ?: e.toString())
                IosLog.append("[fav] list failed page=$target: $error")
            }
        loading = false
    }

    LaunchedEffect(Unit) { load(0) }

    // 冒烟：列表出来了才自动打开第一项（和用户点第一张卡是同一条回调）。
    // 标志是进程级的：从详情返回列表会重新组合，用 remember 会再开一次，变成来回循环。
    LaunchedEffect(smokeOpenFirstAfterMs, entries.size) {
        val wait = smokeOpenFirstAfterMs ?: return@LaunchedEffect
        if (FavSmokeState.opened || entries.isEmpty()) return@LaunchedEffect
        delay(wait)
        FavSmokeState.opened = true
        val first = entries.first()
        IosLog.append("[smoke] fav list open first token=${first.token}")
        onOpenDetail(Site.PICACG, first.id, first.token, first.title)
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("哔咔收藏") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
                actions = {
                    TextButton(onClick = { scope.launch { load(0) } }, enabled = !loading) { Text("刷新") }
                },
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                entries.isEmpty() && loading -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    CircularProgressIndicator()
                }

                entries.isEmpty() && error != null -> FavoritesError(error!!) {
                    scope.launch { load(0) }
                }

                entries.isEmpty() && loadedOnce -> Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("网络收藏是空的", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "在详情页点「收藏 → 加入网络收藏」会出现在这里",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }

                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(entries, key = { it.token }) { item ->
                        SourceGridCard(item) {
                            onOpenDetail(Site.PICACG, item.id, item.token, item.title)
                        }
                    }
                    if (hasMore) {
                        item(span = { GridItemSpan(2) }) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (loading) {
                                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                                } else {
                                    TextButton(onClick = { scope.launch { load(page + 1) } }) {
                                        Text("加载更多（第 ${page + 2} 页）")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 冒烟只开一次（进程级，跨重组保留）。 */
private object FavSmokeState {
    var opened = false
}

@Composable
private fun FavoritesError(message: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
        TextButton(onClick = onRetry, modifier = Modifier.padding(top = 8.dp)) { Text("重试") }
    }
}
