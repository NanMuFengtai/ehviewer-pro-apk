package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ehviewer.core.source.PopularPeriod
import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.SourceQuery
import com.hippo.ehviewer.ios.source.CoreSources
import com.hippo.ehviewer.ios.source.ListEntry
import com.hippo.ehviewer.ios.source.Site
import com.hippo.ehviewer.ios.source.toListEntry
import com.hippo.ehviewer.ios.source.userMessage
import com.hippo.ehviewer.ios.store.HistoryStore
import com.hippo.ehviewer.ios.store.Prefs
import kotlinx.coroutines.launch

/**
 * core 源（当前是 hitomi）的列表页。
 *
 * 和 [GalleryListPage] 并存，不改 E/N/禁 那三个分支：那边是每个站各一套手写解析，
 * 这边只吃 `com.ehviewer.core.source` 的契约，源换了 UI 不用动。
 *
 * 支持：最新（nozomi 索引）、热门（今天/周/月）、文本搜索（b-tree），分页靠滚到底。
 */
@Composable
fun SourceListScreen(
    sourceId: SourceId,
    site: Site,
    mode: ListMode,
    title: String,
    onMenu: () -> Unit,
    onOpenDetail: (Site, Long, String, String) -> Unit,
    /** 当前搜索词点「换源」的回调；null 表示这站不参与换源重搜。 */
    onResearch: ((String) -> Unit)? = null,
    searchText: String = "",
    searchSeq: Int = 0,
    modifier: Modifier = Modifier,
) {
    val wired = CoreSources.has(sourceId)

    val entries = remember { mutableStateListOf<ListEntry>() }
    var pageIndex by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var endReached by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var searchInput by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var period by remember { mutableStateOf(Prefs.getString("hitomi.period") ?: "week") }
    val language = remember { Prefs.getString("hitomi.language")?.takeIf { it.isNotBlank() } ?: "all" }
    // 绅士漫画：分类浏览走 core 的 TAGS 模式，name 传分类 id 或分类名
    var category by remember { mutableStateOf<String?>(null) }
    val isHtmanga = sourceId == SourceId.HTMANGA
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()

    suspend fun load(target: Int, reset: Boolean) {
        if (loading || !wired) return
        loading = true
        error = null
        runCatching {
            val q = SourceQuery(
                mode = when {
                    query.isNotBlank() -> com.ehviewer.core.source.QueryMode.SEARCH
                    isHtmanga && category != null -> com.ehviewer.core.source.QueryMode.TAGS
                    mode == ListMode.POPULAR -> com.ehviewer.core.source.QueryMode.POPULAR
                    else -> com.ehviewer.core.source.QueryMode.LATEST
                },
                text = query,
                tags = if (isHtmanga && category != null) {
                    listOf(com.ehviewer.core.source.SourceTag("category", category!!))
                } else {
                    emptyList()
                },
                language = language,
                period = when (period) {
                    "today" -> PopularPeriod.TODAY
                    "month" -> PopularPeriod.MONTH
                    "year" -> PopularPeriod.YEAR
                    else -> PopularPeriod.WEEK
                },
                page = target,
                pageSize = 25,
            )
            CoreSources.list(sourceId, q)
        }.onSuccess { result ->
            if (reset) entries.clear()
            entries.addAll(result.galleries.map { it.toListEntry() })
            pageIndex = target
            endReached = !result.hasMore || result.galleries.isEmpty()
        }.onFailure { e ->
            error = (e as? SourceException)?.userMessage() ?: (e.message ?: e.toString())
        }
        loading = false
    }

    LaunchedEffect(searchSeq) {
        if (searchSeq > 0 && searchText.isNotBlank()) {
            searchInput = searchText
            query = searchText
            searchOpen = true
        }
    }

    LaunchedEffect(sourceId, mode, query, period, category, wired) {
        entries.clear()
        pageIndex = 0
        endReached = false
        error = null
        if (wired) load(0, reset = true)
    }

    LaunchedEffect(gridState, sourceId, mode, query, wired) {
        snapshotFlow {
            val info = gridState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            last >= info.totalItemsCount - 6 && info.totalItemsCount > 0
        }.collect { nearEnd ->
            if (nearEnd && !loading && !endReached && entries.isNotEmpty()) {
                load(pageIndex + 1, reset = false)
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier.height(56.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onMenu) {
                    Icon(Icons.Default.Menu, contentDescription = "菜单")
                }
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { searchOpen = !searchOpen }) {
                    Icon(Icons.Default.Search, contentDescription = "搜索")
                }
                Box(
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(30.dp)
                        .clip(RoundedCornerShape(50))
                        .background(site.accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(site.short, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (!wired) {
            NotWiredPane(site.label)
            return@Column
        }

        if (searchOpen) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = searchInput,
                    onValueChange = { searchInput = it },
                    placeholder = { Text("搜索 ${site.label}：如 big breasts") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { query = searchInput.trim() }),
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { query = searchInput.trim() }) { Text("搜索") }
                // 搜索词非空才给换源入口：空搜索切过去是「最新」，不是重搜
                if (query.isNotBlank() && onResearch != null) {
                    TextButton(onClick = { onResearch(query) }) { Text("换源") }
                }
                if (query.isNotBlank()) {
                    TextButton(onClick = { searchInput = ""; query = "" }) { Text("清空") }
                }
            }
        }

        // 绅士漫画：分类浏览（core 的 TAGS 模式），「最新」等于不选分类
        if (isHtmanga && query.isBlank()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    PeriodChip("最新", selected = category == null) {
                        category = null
                    }
                }
                items(com.ehviewer.core.source.htmanga.HtmangaEndpoints.categories) { c ->
                    PeriodChip(c.title, selected = category == c.title) {
                        category = c.title
                    }
                }
            }
        }

        // 热门榜单的时间窗，最新/搜索时隐藏
        if (!isHtmanga && mode == ListMode.POPULAR && query.isBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("today" to "今天", "week" to "周", "month" to "月").forEach { (key, label) ->
                    PeriodChip(label, selected = period == key) {
                        period = key
                        Prefs.putString("hitomi.period", key)
                    }
                }
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            when {
                entries.isEmpty() && loading -> CenterProgress()
                entries.isEmpty() && error != null -> SourceErrorPane(error!!) {
                    scope.launch { load(0, true) }
                }
                entries.isEmpty() && !endReached -> CenterProgress()
                entries.isEmpty() -> EmptyPane()
                else -> LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(entries, key = { "${sourceId.key}-${mode.name}-${it.token}-${it.id}" }) { item ->
                        SourceGridCard(item) {
                            HistoryStore.add(site, item.id, item.token, item.title, item.thumb)
                            onOpenDetail(site, item.id, item.token, item.title)
                        }
                    }
                    if (loading) {
                        item(span = { GridItemSpan(2) }) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                contentAlignment = Alignment.Center,
                            ) { CircularProgressIndicator(modifier = Modifier.size(28.dp)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PeriodChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (selected) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

/** 格子卡片。封面走 [HeaderImage]，因为 hitomi 的缩略图必须有 Referer。 */
@Composable
internal fun SourceGridCard(item: ListEntry, onClick: () -> Unit) {
    ElevatedCard(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box {
            CoverImage(
                url = item.thumb,
                headers = item.thumbHeaders,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.67f)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)),
            )
            if (item.pages > 0) {
                Surface(
                    color = Color(0xFF3C6E8F),
                    shape = RoundedCornerShape(bottomStart = 8.dp),
                    modifier = Modifier.align(Alignment.TopEnd),
                ) {
                    Text(
                        text = "${item.pages}",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
    }
}

/** 源没接进 core（比如 hitomi 实现还没合入）时的占位，别只留一个转圈。 */
@Composable
fun NotWiredPane(siteLabel: String) {
    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$siteLabel 还没接上", style = MaterialTheme.typography.titleMedium)
            Text(
                "shared 侧的传输层和界面已就位（Ktor Darwin + core 契约），" +
                    "等 core 里对应的 Source 实现合入，这里自动可用。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
    }
}

/** 源层统一错误面板。文案来自 [userMessage]，和 Android 的口径保持一致。 */
@Composable
fun SourceErrorPane(message: String, onRetry: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("加载失败", style = MaterialTheme.typography.titleMedium)
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
            )
            Button(onClick = onRetry) { Text("重试") }
        }
    }
}

@Composable
private fun CenterProgress() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

@Composable
private fun EmptyPane() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("没有内容", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
