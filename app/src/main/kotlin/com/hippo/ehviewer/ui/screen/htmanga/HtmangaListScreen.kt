package com.hippo.ehviewer.ui.screen.htmanga

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ehviewer.core.model.SiteKey
import com.hippo.ehviewer.ui.screen.research.openUnifiedSearch
import com.hippo.ehviewer.ui.destinations.SourceResearchScreenDestination
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.htmanga.HtmangaEndpoints
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.htmanga.HtmangaRepository
import com.hippo.ehviewer.ui.DrawerHandle
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.destinations.HtmangaDetailScreenDestination
import com.hippo.ehviewer.ui.main.SourceTabStrip
import com.hippo.ehviewer.ui.screen.SearchBarScreen
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator

@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.HtmangaListScreen(
    navigator: DestinationsNavigator,
    args: HtmangaListArgs = HtmangaListArgs(),
    vm: HtmangaListViewModel = viewModel { HtmangaListViewModel(args) },
) = Screen(navigator) {
    val gridState = rememberLazyGridState()
    val searchFieldState = rememberTextFieldState(args.initialQuery)
    var searchBarExpanded by rememberSaveable { mutableStateOf(false) }
    var domainDialog by remember { mutableStateOf(false) }

    // 顶部收不收按「滚动方向」判：往下滑藏、往上一滑就出来。
    // 用嵌套滚动事件在禁漫页收不到上滑，改看列表位置的变化方向，哪一页都灵。
    var headerHidden by remember { mutableStateOf(false) }
    LaunchedEffect(gridState) {
        var lastPos = 0
        snapshotFlow { gridState.firstVisibleItemIndex * 100_000 + gridState.firstVisibleItemScrollOffset }
            .collect { pos ->
                if (pos > lastPos + 8) headerHidden = true
                else if (pos < lastPos - 8) headerHidden = false
                lastPos = pos
            }
    }
    // 下拉刷新的转圈只由「用户真拉过」驱动：绑 vm.loading 会在这家伙卡住时一直转，
    // PullToRefreshBox 会因此吞掉所有竖向手势（连上滑都不响应）。
    var pullRefreshing by remember { mutableStateOf(false) }
    LaunchedEffect(vm.loading) { if (!vm.loading) pullRefreshing = false }

    DrawerHandle(!searchBarExpanded)

    LaunchedEffect(Unit) { vm.ensureLoaded() }

    LaunchedEffect(gridState, vm) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { last ->
                if (last >= vm.items.size - 6) vm.loadMore()
            }
    }

    if (domainDialog) {
        HtmangaDomainDialog(onDismiss = { domainDialog = false })
    }

    SearchBarScreen(
        onApplySearch = { text ->
            // 纯数字当作品 id 直接进详情（wnacg 的 id 是纯数字，方便贴编号）
            val id = text.trim()
            if (id.length in 4..10 && id.all { it.isDigit() }) {
                navigator.navigate(HtmangaDetailScreenDestination(HtmangaDetailArgs(id)))
            } else {
                navigator.openUnifiedSearch(SiteKey.HTMANGA, text)
            }
        },
        expanded = searchBarExpanded,
        onExpandedChange = { searchBarExpanded = it },
        title = when {
            vm.appliedQuery.isNotBlank() -> vm.appliedQuery
            vm.category >= 0 -> HtmangaEndpoints.categories.firstOrNull { it.id == vm.category }?.title ?: "分类"
            else -> "最新"
        },
        searchFieldHint = "搜标题关键词，如 汉化",
        searchFieldState = searchFieldState,
        searchBarOffsetY = { if (headerHidden) -600 else 0 },
        onRefresh = {
            pullRefreshing = true
            vm.reload()
        },
        isRefreshing = pullRefreshing,
        topStrip = { SourceTabStrip() },
        // 折叠态不留按钮；刷新和域名设置挪到展开态。
        trailingIcon = {},
        expandedTrailing = {
            IconButton(onClick = { vm.reload() }) {
                Icon(imageVector = Icons.Default.Refresh, contentDescription = "刷新")
            }
            IconButton(onClick = { domainDialog = true }) {
                Icon(imageVector = Icons.Default.Settings, contentDescription = "wnacg 域名")
            }
        },
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .padding(contentPadding)
                .fillMaxSize()
                
        ) {
            if (vm.appliedQuery.isBlank()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(HtmangaEndpoints.categories, key = { it.id }) { category ->
                        FilterChip(
                            selected = vm.category == category.id,
                            onClick = { vm.chooseCategory(category.id) },
                            label = { Text(text = category.title) },
                        )
                    }
                }
            }
            val failure = vm.error
            when {
                vm.items.isEmpty() && vm.loading -> Centered { CircularProgressIndicator() }
                vm.items.isEmpty() && failure != null -> Centered {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = failure,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "重试",
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.small)
                                .clickable { vm.reload() }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                vm.items.isEmpty() -> Centered { Text(text = "没有结果") }
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    state = gridState,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(vm.items, key = { it.id }) { item ->
                        HtmangaCard(item) {
                            navigator.navigate(HtmangaDetailScreenDestination(HtmangaDetailArgs(item.id)))
                        }
                    }
                    if (vm.loading) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun HtmangaCard(item: SourceGallery, onClick: () -> Unit) {
    Column(modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable(onClick = onClick)) {
        HtmangaCover(
            image = item.cover,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .clip(MaterialTheme.shapes.medium),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = buildString {
                append(item.pageCount)
                append('P')
                val kind = item.kind
                if (!kind.isNullOrBlank()) {
                    append(" · ")
                    append(kind)
                }
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 站点域名兜底：官方有备用镜像，被墙/被拦时可以手填一个。 */
@Composable
private fun HtmangaDomainDialog(onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(Settings.htmangaBaseUrl.value) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = "wnacg 域名") },
        text = {
            Column {
                Text(
                    text = "留空用默认 www.wnacg.com；访问不了时填备用镜像，例如 https://www.wnacg.ru。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text(text = "https://…") },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    Settings.htmangaBaseUrl.value = text.trim()
                    // 立刻重建源实例
                    runCatching { HtmangaRepository.source() }
                    onDismiss()
                },
            ) {
                Text(text = "保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(text = "取消") }
        },
    )
}
