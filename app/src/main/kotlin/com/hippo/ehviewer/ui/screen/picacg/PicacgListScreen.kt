package com.hippo.ehviewer.ui.screen.picacg

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.background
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ehviewer.core.model.SiteKey
import com.hippo.ehviewer.ui.screen.research.openUnifiedSearch
import com.hippo.ehviewer.ui.destinations.SourceResearchScreenDestination
import com.ehviewer.core.source.SourceGallery
import com.hippo.ehviewer.ui.DrawerHandle
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.destinations.PicacgAccountScreenDestination
import com.hippo.ehviewer.ui.destinations.PicacgDetailScreenDestination
import com.hippo.ehviewer.ui.main.SourceTabStrip
import com.hippo.ehviewer.ui.screen.SearchBarScreen
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator

private val PICACG_PERIODS = listOf("today", "week", "month")

/**
 * 哔咔列表页：最新 / 热门 / 分类 / 搜索。
 *
 * 必须登录：没登录时不发请求，整页只有一个「去登录」——
 * 这跟其他源不一样，用户第一次进来要能看懂。
 */
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.PicacgListScreen(
    navigator: DestinationsNavigator,
    args: PicacgListArgs = PicacgListArgs(),
    vm: PicacgListViewModel = viewModel { PicacgListViewModel(args) },
) = Screen(navigator) {
    val gridState = rememberLazyGridState()
    val searchFieldState = rememberTextFieldState(args.initialQuery)
    var searchBarExpanded by rememberSaveable { mutableStateOf(false) }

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

    // 从账号页回来时刷新登录态：刚登录的话，列表要自动拉起来
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.onResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(gridState, vm) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { last ->
                if (last >= vm.items.size - 6) vm.loadMore()
            }
    }

    SearchBarScreen(
        onApplySearch = { text ->
            navigator.openUnifiedSearch(SiteKey.PICACG, text)
        },
        expanded = searchBarExpanded,
        onExpandedChange = {
            searchBarExpanded = it
            if (!it) vm.onResume()
        },
        title = when {
            vm.appliedQuery.isNotBlank() -> "${vm.appliedQuery} · 哔咔"
            args.mode == PICACG_MODE_POPULAR -> "热门 · ${picacgPeriodLabel(vm.period)} · 哔咔"
            args.mode == PICACG_MODE_CATEGORY -> "分类 · ${vm.category.ifBlank { "哔咔" }} · 哔咔"
            args.mode == PICACG_MODE_FAVORITES -> "收藏 · 哔咔"
            else -> "最新 · 哔咔"
        },
        searchFieldHint = "搜标题或标签",
        searchFieldState = searchFieldState,
        searchBarOffsetY = { if (headerHidden) -600 else 0 },
        onRefresh = {
            pullRefreshing = true
            vm.reload()
        },
        isRefreshing = pullRefreshing,
        topStrip = { SourceTabStrip() },
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .padding(contentPadding)
                .fillMaxSize()
                
        ) {
            if (!vm.signedIn) {
                PicacgLoginGate(
                    onLogin = { navigator.navigate(PicacgAccountScreenDestination) },
                )
                return@Column
            }

            if (args.mode == PICACG_MODE_POPULAR && vm.appliedQuery.isBlank()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(PICACG_PERIODS) { period ->
                        FilterChip(
                            selected = vm.period == period,
                            onClick = { vm.choosePeriod(period) },
                            label = { Text(text = picacgPeriodLabel(period)) },
                        )
                    }
                }
            }

            if (args.mode == PICACG_MODE_CATEGORY && vm.appliedQuery.isBlank() && vm.categories.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(vm.categories) { name ->
                        FilterChip(
                            selected = vm.category == name,
                            onClick = { vm.chooseCategory(name) },
                            label = { Text(text = name) },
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
                vm.items.isEmpty() && args.mode == PICACG_MODE_FAVORITES -> Centered {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(text = "还没有网络收藏", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "在详情页点「收藏 → 加入网络收藏」，这里就会列出来",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        PicacgCard(item) {
                            navigator.navigate(PicacgDetailScreenDestination(item.id))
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

/** 未登录时的整页提示：不重试、不空列表，只给一个明确的去处。 */
@Composable
private fun PicacgLoginGate(onLogin: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "哔咔需要登录",
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "哔咔不登录拿不到列表和详情，游客模式没有内容",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = "去登录",
                modifier = Modifier
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .clickable(onClick = onLogin)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun PicacgCard(item: SourceGallery, onClick: () -> Unit) {
    Column(modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable(onClick = onClick)) {
        PicacgImage(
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
                item.subtitle?.takeIf { it.isNotBlank() }?.let {
                    append(" · ")
                    append(it)
                }
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
