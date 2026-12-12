package com.hippo.ehviewer.ui.screen.research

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.SourceGallery
import com.hippo.ehviewer.nhentai.NhentaiApi
import com.hippo.ehviewer.nhentai.NhentaiCdn
import com.hippo.ehviewer.search.GalleryKey
import com.hippo.ehviewer.search.LocalMirror
import com.hippo.ehviewer.search.LocalMirrorState
import com.hippo.ehviewer.ui.DrawerHandle
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.destinations.HitomiDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.HtmangaDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.JmDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.NhentaiDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.PicacgDetailScreenDestination
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.hippo.ehviewer.ui.main.requestOf
import com.hippo.ehviewer.ui.screen.asDst
import com.hippo.ehviewer.ui.screen.hitomi.HitomiCover
import com.hippo.ehviewer.ui.screen.hitomi.HitomiDetailArgs
import com.hippo.ehviewer.ui.screen.htmanga.HtmangaDetailArgs
import com.hippo.ehviewer.ui.screen.jm.JmDetailArgs
import com.hippo.ehviewer.ui.screen.nhentai.NhentaiDetailArgs
import com.hippo.ehviewer.ui.screen.picacg.PicacgImage
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 每段自动翻页的上限（3 页上下）。
 *
 * 为什么不是无限自动翻：段是竖着堆的，第一段一直延长的话，后面的源（尤其禁漫）永远滚不到。
 * 到上限后段尾给「继续加载」按钮，用户想往下翻自己点。
 */
private const val AUTO_PAGE_LIMIT = 75

/**
 * 换源重搜结果页。
 *
 * 一次只展示一个源，卡片带 E/N/H 角标，`key = "site:id"` 防两站同 id 串味；
 * 顶栏 chip 换源，不写 `Settings.contentSource`——退出这一页回原站。
 */
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.SourceResearchScreen(
    navigator: DestinationsNavigator,
    source: String = SiteKey.HITOMI,
    query: String = "",
    vm: SourceResearchViewModel = viewModel { SourceResearchViewModel(researchSourceOfSiteKey(source), query) },
) = Screen(navigator) {
    val gridState = rememberLazyGridState()
    val current = vm.current
    val state = vm.stateOf(current)

    DrawerHandle(true)

    // 这个页面现在是「全源搜索」：进来先把五个源都拉一页，按源分段显示；
    // 顶栏 chip 可以收窄到某一个源（那一步只隐藏聚合视图，不丢已取的结果）。
    LaunchedEffect(Unit) { vm.loadAll() }

    // 换源时恢复该源自己的滚动位置（内容不同，不跨源继承）
    LaunchedEffect(vm.current) {
        val saved = vm.stateOf().scrollIndex
        if (saved > 0) gridState.scrollToItem(saved)
    }
    LaunchedEffect(gridState) {
        snapshotFlow { gridState.firstVisibleItemIndex }
            .collect { vm.stateOf().scrollIndex = it }
    }
    LaunchedEffect(gridState, vm.current) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { last ->
                if (last >= state.items.size - 6) vm.loadMore()
            }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "搜「$query」· ${if (vm.showAll) "全部源" else current.displayName}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = if (vm.showAll) "五个源一起搜，按源分段" else "换源重搜，结果不混排",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = { NavigationIcon() },
                actions = {
                    IconButton(onClick = { vm.retry() }) {
                        Icon(imageVector = Icons.Default.Refresh, contentDescription = "重试")
                    }
                },
            )
        },
    ) { contentPadding ->
        Column(modifier = Modifier.padding(contentPadding).fillMaxSize()) {
            SourceResearchChips(
                allSelected = vm.showAll,
                current = current,
                onSelect = vm::switchTo,
                onSelectAll = { vm.loadAll() },
            )

            if (vm.showAll) {
                AllSourcesGrid(
                    vm = vm,
                    onOpen = { open(navigator, it) },
                    onOpenJm = { id -> navigator.navigate(JmDetailScreenDestination(JmDetailArgs(id))) },
                )
                return@Column
            }

            // 单源视图也要画那两个标记：和「全部源」用同一套查询，只是 key 只来自当前这一源
            val marks = rememberLocalMarks(
                buildList { state.items.forEach { item -> LocalMirror.keyOf(state.source.siteKey, item.id)?.let(::add) } },
            )
            fun markOf(id: String): LocalMirrorState = LocalMirror.keyOf(state.source.siteKey, id)?.let { marks[it] } ?: LocalMirrorState()

            val mapping = state.mapping
            val unsupported = mapping?.unsupported
            mapping?.notices?.forEach { notice ->
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }

            when {
                unsupported != null -> Centered {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = unsupported.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "上面切到 E / H 再试",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                state.items.isEmpty() && state.loading -> Centered { CircularProgressIndicator() }
                state.items.isEmpty() && state.error != null -> Centered {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = state.error.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "重试",
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.small)
                                .clickable { vm.retry() }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                state.items.isEmpty() && state.loaded -> Centered {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "${current.displayName} 里没找到「$query」",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "换个源试试",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    state = gridState,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(state.items, key = { it.key }) { item ->
                        ResearchCard(item, markOf(item.id)) { open(navigator, item) }
                    }
                    if (state.loading) {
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

/** 换源 chip 行。当前源高亮，点别的源带走同一个查询。 */
@Composable
private fun SourceResearchChips(
    allSelected: Boolean,
    current: ResearchSource,
    onSelect: (ResearchSource) -> Unit,
    onSelectAll: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = allSelected,
            onClick = onSelectAll,
            label = { Text(text = "全部") },
        )
        ResearchSource.entries.forEach { source ->
            FilterChip(
                selected = !allSelected && source == current,
                onClick = { onSelect(source) },
                label = { Text(text = source.label) },
            )
        }
    }
}

/**
 * 「全部源」聚合视图：一段一个源，段头写明这一家搜到几条 / 搜索中 / 失败可重试。
 *
 * 段头是整行（GridItemSpan(maxLineSpan)），卡片仍旧三列，key 用 "site:id" 保证两站同 id 不串。
 */
@Composable
private fun AllSourcesGrid(
    vm: SourceResearchViewModel,
    onOpen: (ResearchItem) -> Unit,
    onOpenJm: (Long) -> Unit,
) {
    // 这一页所有结果（含禁漫那段）的本地状态一次查完：卡片角上要画「已收藏 / 已下载」。
    // key 用 LocalMirror.keyOf 统一口径——哔咔的 24 位 ObjectId 会自动转成库里的 gid。
    val marks = rememberLocalMarks(
        buildList {
            ResearchSource.entries.forEach { source ->
                vm.stateOf(source).items.forEach { item ->
                    LocalMirror.keyOf(source.siteKey, item.id)?.let(::add)
                }
            }
            vm.jm.items.forEach { album ->
                LocalMirror.keyOf(SiteKey.JM, album.albumId.toString())?.let(::add)
            }
        },
    )
    fun markOf(site: String, id: String): LocalMirrorState = LocalMirror.keyOf(site, id)?.let { marks[it] } ?: LocalMirrorState()

    Column(modifier = Modifier.fillMaxSize()) {
        // 某个源超时：只在顶部提示一句，不挡住其它源的结果（用户要的是「断一个源其它照出」）
        vm.timeoutNotice?.let { notice ->
            Text(
                text = notice,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }

        val gridState = rememberLazyGridState()

        // 每一段各自到底各自翻页：按「最后可见 index 落在哪一段」算，六源互不阻塞。
        // 段占用 = 段头 1 + 已加载条数 + 加载指示 1（有的话）。
        LaunchedEffect(gridState, vm) {
            snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                .distinctUntilChanged()
                .collect { last ->
                    if (last < 0) return@collect
                    var cursor = 0
                    for (source in ResearchSource.entries) {
                        val st = vm.stateOf(source)
                        val span = 1 + st.items.size + if (st.loading) 1 else 0
                        if (last < cursor + span) {
                            // 每段自动翻页有上限（AUTO_PAGE_LIMIT 条），否则第一段会无限延长，
                            // 后面的源永远滚不到；到上限后改成段尾的「加载更多」按钮
                            if (st.items.size < AUTO_PAGE_LIMIT) vm.loadMore(source)
                            return@collect
                        }
                        cursor += span
                    }
                    // 剩下的都属于禁漫那段
                    if (vm.jm.items.size < AUTO_PAGE_LIMIT) vm.loadMoreJm()
                }
        }

        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(3),
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            ResearchSource.entries.forEach { source ->
                val state = vm.stateOf(source)
                item(span = { GridItemSpan(maxLineSpan) }, key = "section-${source.name}") {
                    SourceSectionHeader(source = source, state = state, onRetry = { vm.reload(source) })
                }
                items(state.items, key = { it.key }) { item ->
                    ResearchCard(item, markOf(source.siteKey, item.id)) { onOpen(item) }
                }
                if (state.loading) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "loading-${source.name}") {
                        Box(Modifier.fillMaxWidth().padding(6.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp))
                        }
                    }
                } else if (state.hasMore && state.items.size >= AUTO_PAGE_LIMIT) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "more-${source.name}") {
                        Text(
                            text = "继续加载 ${source.displayName}（已 ${state.items.size} 条）",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .clickable { vm.loadMore(source) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
            }

            // 禁漫单独一段：它的搜索接口和别的站不是一套（见 JmSearchState 的注释）
            val jm = vm.jm
            item(span = { GridItemSpan(maxLineSpan) }, key = "section-jm") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(text = "禁漫", style = MaterialTheme.typography.titleSmall)
                    val hint = when {
                        jm.error != null -> "失败"
                        jm.loading && jm.items.isEmpty() -> "搜索中…"
                        jm.loaded && jm.items.isEmpty() -> "没找到"
                        else -> "${jm.items.size} 条"
                    }
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (jm.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    if (jm.error != null) {
                        Text(
                            text = "重试",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.small)
                                .clickable { vm.loadJm() }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            items(jm.items, key = { "jm-${it.albumId}" }) { item ->
                JmResearchCard(item, markOf(SiteKey.JM, item.albumId.toString())) { onOpenJm(item.albumId) }
            }
            if (jm.loading) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "loading-jm") {
                    Box(Modifier.fillMaxWidth().padding(6.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp))
                    }
                }
            } else if (jm.hasMore && jm.items.size >= AUTO_PAGE_LIMIT) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "more-jm") {
                    Text(
                        text = "继续加载 禁漫（已 ${jm.items.size} 条）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .clickable { vm.loadMoreJm() }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

/** 禁漫在聚合结果里的卡片：封面走禁漫自己的候选域名，跟它列表页一致。 */
@Composable
private fun JmResearchCard(
    item: com.hippo.ehviewer.jm.JmApi.AlbumItem,
    mark: LocalMirrorState,
    onClick: () -> Unit,
) {
    Column(modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable(onClick = onClick)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            AsyncImage(
                model = com.hippo.ehviewer.jm.JmApi.coverCandidates(item.albumId).first(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            LocalMarkRow(mark, modifier = Modifier.align(Alignment.TopEnd))
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = item.name,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = item.author.ifBlank { item.category.title },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 订阅这一页所有结果的本地状态，返回 `GalleryKey → 状态`。
 *
 * 数据源是 [LocalMirror.observe]：它挂了收藏变更（`FavouriteStatusRouter`）与下载变更
 * （`DownloadManager.notifyFlow`），用户在详情页点了收藏、或者起了下载，回到列表时
 * 标记会自己变，不需要重进页面。
 *
 * [keys] 变了（加载出新的一页、换了搜索词）就重启一次订阅；key 一样就不重订。
 */
@Composable
private fun rememberLocalMarks(keys: List<GalleryKey>): Map<GalleryKey, LocalMirrorState> {
    var marks by remember { mutableStateOf(emptyMap<GalleryKey, LocalMirrorState>()) }
    LaunchedEffect(keys) {
        if (keys.isEmpty()) {
            marks = emptyMap()
            return@LaunchedEffect
        }
        LocalMirror.observe(keys).collect { marks = it }
    }
    return marks
}

/**
 * 卡片右上角的两个小标：已收藏（心）/ 已下载（箭头）。
 *
 * 刻意做小、半透明底：搜索结果是拿来扫的，标记只在「你已经有了这本」时出现，
 * 没有标记就是最常见的情况，不能让它抢封面和标题的注意力。
 * contentDescription 写死中文，方便冒烟脚本用 uiautomator 认。
 */
@Composable
private fun LocalMarkRow(mark: LocalMirrorState, modifier: Modifier = Modifier) {
    if (!mark.marked) return
    Row(modifier = modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        if (mark.favorited) {
            LocalMarkBadge(contentDescription = "已收藏") {
                Icon(
                    imageVector = Icons.Default.Favorite,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(11.dp),
                )
            }
        }
        if (mark.downloaded) {
            LocalMarkBadge(contentDescription = "已下载") {
                Icon(
                    imageVector = Icons.Default.Download,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(11.dp),
                )
            }
        }
    }
}

@Composable
private fun LocalMarkBadge(contentDescription: String, icon: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f))
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        icon()
    }
}

@Composable
private fun SourceSectionHeader(source: ResearchSource, state: SourceListState, onRetry: () -> Unit) {
    val failed = state.error != null
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text = source.displayName, style = MaterialTheme.typography.titleSmall)
        val hint = when {
            failed -> "失败"
            state.loading && state.items.isEmpty() -> "搜索中…"
            state.mapping?.canSearch == false -> "这个查询它不支持"
            state.loaded && state.items.isEmpty() -> "没找到"
            else -> "${state.items.size} 条"
        }
        Text(
            text = hint,
            style = MaterialTheme.typography.labelSmall,
            color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        if (failed) {
            Text(
                text = "重试",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(MaterialTheme.shapes.small)
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

private fun open(navigator: DestinationsNavigator, item: ResearchItem) {
    when (item.source) {
        ResearchSource.EH -> {
            val info = item.payload as? BaseGalleryInfo ?: return
            navigator.navigate(info.asDst())
        }
        ResearchSource.NHENTAI -> navigator.navigate(NhentaiDetailScreenDestination(NhentaiDetailArgs(item.id.toLongOrNull() ?: return)))
        ResearchSource.HITOMI -> navigator.navigate(HitomiDetailScreenDestination(HitomiDetailArgs(item.id)))
        ResearchSource.HTMANGA -> navigator.navigate(HtmangaDetailScreenDestination(HtmangaDetailArgs(item.id)))
        // 哔咔的 id 是 24 位十六进制字符串，详情页直接吃字符串
        ResearchSource.PICACG -> navigator.navigate(PicacgDetailScreenDestination(item.id))
    }
}

@Composable
private fun ResearchCard(item: ResearchItem, mark: LocalMirrorState, onClick: () -> Unit) {
    Column(modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable(onClick = onClick)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            when (item.source) {
                ResearchSource.EH -> {
                    val info = item.payload as? BaseGalleryInfo
                    if (info != null) {
                        AsyncImage(
                            model = requestOf(info),
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
                ResearchSource.NHENTAI -> {
                    val gallery = item.payload as? NhentaiApi.GalleryItem
                    val url = remember(gallery?.thumbnail) { gallery?.let { NhentaiCdn.thumb(it.thumbnail) } }
                    if (url != null) {
                        AsyncImage(
                            model = url,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
                ResearchSource.HITOMI -> {
                    val gallery = item.payload as? SourceGallery
                    HitomiCover(image = gallery?.cover, modifier = Modifier.fillMaxSize())
                }
                ResearchSource.HTMANGA -> {
                    // 绅士漫画的图没有防盗链，直接交给 Coil
                    val gallery = item.payload as? SourceGallery
                    AsyncImage(
                        model = gallery?.cover?.primaryUrl,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                ResearchSource.PICACG -> {
                    // 走 picacg 现有封面组件（Coil）
                    val gallery = item.payload as? SourceGallery
                    PicacgImage(image = gallery?.cover, modifier = Modifier.fillMaxSize())
                }
            }
            SourceBadge(
                label = item.source.label,
                modifier = Modifier.align(Alignment.TopStart).padding(4.dp),
            )
            LocalMarkRow(mark, modifier = Modifier.align(Alignment.TopEnd))
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = buildString {
                append(item.pages)
                append('P')
                item.language?.takeIf { it.isNotBlank() }?.let {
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

/** 卡片左上角的来源角标。 */
@Composable
private fun SourceBadge(label: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(MaterialTheme.shapes.extraSmall)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}
