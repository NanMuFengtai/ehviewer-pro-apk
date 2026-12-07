package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.SourceTag
import com.ehviewer.core.source.picacg.PicacgFake
import com.ehviewer.core.source.picacg.PicacgId
import com.hippo.ehviewer.ios.download.DownloadStore
import com.hippo.ehviewer.ios.download.IosDownloader
import com.hippo.ehviewer.ios.source.CoreSources
import com.hippo.ehviewer.ios.source.IosPicacg
import com.hippo.ehviewer.ios.source.IosRelated
import com.hippo.ehviewer.ios.source.ListEntry
import com.hippo.ehviewer.ios.source.ReadProgress
import com.hippo.ehviewer.ios.source.Site
import com.hippo.ehviewer.ios.source.groupByNamespace
import com.hippo.ehviewer.ios.source.userMessage
import com.hippo.ehviewer.ios.net.IosLog
import com.hippo.ehviewer.ios.store.LocalFavoritesStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * core 源的详情页。
 *
 * 页表直接来自 `SourceGalleryDetail.pages`（hitomi 的 galleries/{id}.js 一次给全），
 * 每页带自己的 `headers`，进阅读器时要原样透传，否则图 404。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceDetailScreen(
    sourceId: SourceId,
    site: Site,
    galleryIdText: String,
    fallbackTitle: String,
    onBack: () -> Unit,
    onRead: (Site, Long, String, String, List<PageRef>) -> Unit,
    onTagClick: (String) -> Unit = {},
    onOpenRelated: (Site, Long, String, String) -> Unit = { _, _, _, _ -> },
    autoScrollToRelated: Boolean = false,
    /**
     * 冒烟专用（正式包恒 null）：在收藏菜单上做一串确定性动作。
     *
     * - `menu`：开菜单；
     * - `add`：开菜单 → 3.7s 点「加入网络收藏」→ 6.2s 关菜单；
     * - `unfav-back`：1.5s 移出网络收藏 → 3s 返回（验列表回来要刷新）。
     */
    smokeFav: String? = null,
    modifier: Modifier = Modifier,
) {
    var detail by remember { mutableStateOf<SourceGalleryDetail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    // picacg 多话：当前选中的那一话（null = 源默认话，一般是第 1 话）。
    // 别的源没有章节概念，这两个值一直是空/初始值，不影响原来的行为。
    var chapterId by remember(sourceId, galleryIdText) { mutableStateOf<String?>(null) }
    var loadingChapter by remember { mutableStateOf(false) }
    // hitomi 的相关推荐：core 详情里带 relatedIds，逐个取详情补封面
    var related by remember { mutableStateOf<List<ListEntry>>(emptyList()) }
    // 本地收藏：这两个源没有账号体系，只有本地这一条轴（和 Android 的 hitomi/htmanga 一致）
    var localFav by remember(sourceId, galleryIdText) {
        mutableStateOf(LocalFavoritesStore.isFavorite(site, galleryIdText.toLongOrNull() ?: 0L))
    }
    val scope = rememberCoroutineScope()

    // ---------- 收藏两条轴 ----------
    // 本地收藏 = 这条记录（EhDB 那套，五站共用）；网络收藏 = 站点那边（目前只有哔咔）。
    // 两条独立的轴，任一条为真按钮就显示「已收藏」。别的源 networkSupported=false，
    // 这一整块不参与，行为和老版本一致。
    val networkSupported = sourceId == SourceId.PICACG
    var netFav by remember(sourceId, galleryIdText) { mutableStateOf(false) }
    var netBusy by remember { mutableStateOf(false) }
    var netError by remember { mutableStateOf<String?>(null) }
    var networkLoggedIn by remember(sourceId) { mutableStateOf(false) }
    var favMenuOpen by remember { mutableStateOf(false) }

    // 行文案和按钮都吃这两个值，所以菜单关掉后也要能刷出来
    suspend fun refreshNetworkFav() {
        if (!networkSupported) return
        networkLoggedIn = IosPicacg.signedIn()
        if (!networkLoggedIn) {
            netFav = false
            return
        }
        netFav = runCatching { IosPicacg.favoriteState(galleryIdText) }
            .onFailure { IosLog.append("[fav] picacg state failed: ${it.message}") }
            .getOrDefault(false)
    }

    fun openFavMenu() {
        netError = null
        networkLoggedIn = IosPicacg.signedIn()
        favMenuOpen = true
        IosLog.append(
            "[fav] picacg menu open loggedIn=$networkLoggedIn net=$netFav local=$localFav",
        )
    }

    fun toggleNetworkFav(target: Boolean) {
        if (netBusy) return
        scope.launch {
            netBusy = true
            netError = null
            runCatching { IosPicacg.setFavorite(galleryIdText, target) }
                .onSuccess {
                    netFav = target
                    IosLog.append("[fav] picacg network=$target id=$galleryIdText")
                }
                .onFailure { e ->
                    // 失败不假装成功：行文案不动，菜单里写明原因
                    netError = (e as? SourceException)?.userMessage() ?: (e.message ?: e.toString())
                    IosLog.append("[fav] picacg network failed: $netError")
                }
            netBusy = false
        }
    }

    LaunchedEffect(sourceId, galleryIdText) { refreshNetworkFav() }

    // 冒烟：在菜单上做一串确定性动作（走的是和点击完全相同的几个函数）
    LaunchedEffect(smokeFav) {
        when (smokeFav) {
            null -> return@LaunchedEffect
            "menu" -> {
                delay(1_200)
                openFavMenu()
            }

            "add" -> {
                delay(1_200)
                openFavMenu()
                delay(2_500)
                toggleNetworkFav(true)
                delay(2_500)
                favMenuOpen = false
            }

            // 会话过期：页面已经拿到数据，再把假会话设成未登录，然后开菜单
            "signedout" -> {
                delay(2_000)
                PicacgFake.signedOut = true
                IosLog.append("[smoke] fav signedOut=true -> open menu")
                delay(300)
                openFavMenu()
            }

            "unfav-back" -> {
                delay(1_500)
                toggleNetworkFav(false)
                delay(1_500)
                onBack()
            }
        }
    }

    LaunchedEffect(sourceId, galleryIdText) {
        loading = true
        error = null
        chapterId = null
        runCatching { CoreSources.detail(sourceId, galleryIdText) }
            .onSuccess { detail = it }
            .onFailure { e ->
                error = (e as? SourceException)?.userMessage() ?: (e.message ?: e.toString())
            }
        loading = false
    }

    // 相关推荐：hitomi / 绅士漫画都有（core 的 relatedIds），其它源暂时跳过
    LaunchedEffect(detail, sourceId) {
        val d = detail ?: return@LaunchedEffect
        related = when (sourceId) {
            SourceId.HITOMI -> IosRelated.loadHitomi(d)
            SourceId.HTMANGA -> IosRelated.loadHtmanga(d)
            else -> emptyList()
        }
    }

    val gallery = detail?.gallery
    val title = gallery?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle
    val pageCount = gallery?.pageCount ?: detail?.pages?.size ?: 0

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
                actions = {
                    // 哔咔：顶栏也是收藏入口（和 Android 同一位置），点开是两条轴的菜单
                    if (networkSupported) {
                        TextButton(onClick = { openFavMenu() }) {
                            Text(if (localFav || netFav) "已收藏" else "收藏")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }

                error != null -> SourceErrorPane(error!!) { /* 详情重试靠返回再进 */ }

                gallery != null -> {
                    // detail 是 remember 出来的委托变量，不能智能转换，这里先落成本地值
                    val d = detail
                    val artists = d?.artists.orEmpty()
                    val groups = d?.groups.orEmpty()
                    val parodies = d?.parodies.orEmpty()
                    val characters = d?.characters.orEmpty()
                    val pageRefs = d?.pages.orEmpty().map { img ->
                        PageRef(
                            url = img.primaryUrl,
                            width = img.width,
                            height = img.height,
                            headers = img.headers,
                        )
                    }

                    val scrollState = rememberScrollState()
                    // 冒烟用：底部内容（相关推荐、「續讀」按钮）截图拿不到，所以自动滚到底。
                    // 不能只等 related：相关推荐是 8 次详情请求，慢的时候截图早就拍了；
                    // 详情一渲染先滚一次，related 到了再由 key 变化滚第二次。
                    LaunchedEffect(detail, related, autoScrollToRelated) {
                        if (!autoScrollToRelated) return@LaunchedEffect
                        delay(600)
                        scrollState.animateScrollTo(scrollState.maxValue)
                        if (related.isNotEmpty()) {
                            delay(300)
                            scrollState.animateScrollTo(scrollState.maxValue)
                        }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CoverImage(
                            url = gallery.cover?.primaryUrl.orEmpty(),
                            headers = gallery.cover?.headers.orEmpty(),
                            contentDescription = title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(0.72f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)),
                        )

                        Text(title, style = MaterialTheme.typography.titleLarge)

                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            if (pageCount > 0) MetaText("$pageCount 页")
                            gallery.language?.let { MetaText(it) }
                            gallery.kind?.let { MetaText(it) }
                            gallery.publishedAt?.let { MetaText(it.toString().take(10)) }
                        }

                        if (artists.isNotEmpty()) MetaLine("画师", artists.joinToString(" / "))
                        if (groups.isNotEmpty()) MetaLine("社团", groups.joinToString(" / "))
                        if (parodies.isNotEmpty()) MetaLine("原作", parodies.joinToString(" / "))
                        if (characters.isNotEmpty()) MetaLine("角色", characters.joinToString(" / "))

                        if (gallery.hasVideo) {
                            Text(
                                "视频画廊：本批只显示封面，暂不支持播放。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        val tagGroups = gallery.tags.groupByNamespace()
                        if (tagGroups.isNotEmpty()) {
                            TagSection(tagGroups, onTagClick)
                        }

                        // 哔咔多话：一话一行。左侧点标题进阅读器读那一话，右侧是这一话的下载/删除。
                        // 单话源 chapters 为空，这一段不出现（整本下载由下面的 DownloadActionBar 负责）。
                        val chapters = d?.chapters.orEmpty()
                        if (chapters.size > 1) {
                            val chapterPages = rememberChapterDownloadStates(site, galleryIdText)
                            var pendingDelete by remember(site, galleryIdText) {
                                mutableStateOf<com.ehviewer.core.source.SourceChapter?>(null)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    if (loadingChapter) "共 ${chapters.size} 話 · 载入中…" else "共 ${chapters.size} 話",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                chapters.forEach { ch ->
                                    val downloadedPages = chapterPages[ch.id]
                                    val selected = (chapterId ?: chapters.first().id) == ch.id
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            "${ch.index + 1}. ${ch.title.ifBlank { "第 ${ch.index + 1} 話" }}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = if (selected) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier
                                                .weight(1f)
                                                .clickable(enabled = !loadingChapter) {
                                                    scope.launch {
                                                        loadingChapter = true
                                                        runCatching {
                                                            CoreSources.detail(
                                                                sourceId,
                                                                galleryIdText,
                                                                ch.id,
                                                                includeRelated = false,
                                                            )
                                                        }.onSuccess { fresh ->
                                                            detail = d?.copy(pages = fresh.pages, chapters = fresh.chapters)
                                                            chapterId = ch.id
                                                            val refs = fresh.pages.map { img ->
                                                                PageRef(
                                                                    url = img.primaryUrl,
                                                                    width = img.width,
                                                                    height = img.height,
                                                                    headers = img.headers,
                                                                )
                                                            }
                                                            if (refs.isNotEmpty()) {
                                                                val readId = if (sourceId == SourceId.PICACG) {
                                                                    runCatching { PicacgId.toLongGid(galleryIdText) }
                                                                        .getOrDefault(0L)
                                                                } else {
                                                                    galleryIdText.toLongOrNull() ?: 0L
                                                                }
                                                                onRead(site, readId, galleryIdText, title, refs)
                                                            }
                                                        }.onFailure { e ->
                                                            error = (e as? SourceException)?.userMessage()
                                                                ?: (e.message ?: e.toString())
                                                        }
                                                        loadingChapter = false
                                                    }
                                                }
                                                .padding(vertical = 8.dp),
                                        )
                                        if (downloadedPages != null) {
                                            TextButton(onClick = { pendingDelete = ch }) {
                                                Text("已下载 $downloadedPages 页", style = MaterialTheme.typography.labelMedium)
                                            }
                                        } else {
                                            TextButton(
                                                onClick = {
                                                    IosDownloader.start(
                                                        site = site,
                                                        sourceId = sourceId,
                                                        galleryId = galleryIdText,
                                                        chapterId = ch.id,
                                                    )
                                                },
                                            ) {
                                                Text("下载", style = MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                    }
                                }
                            }
                            pendingDelete?.let { ch ->
                                AlertDialog(
                                    onDismissRequest = { pendingDelete = null },
                                    text = { Text("删除「${ch.title.ifBlank { "第 ${ch.index + 1} 話" }}」这一话的下载？") },
                                    confirmButton = {
                                        TextButton(onClick = {
                                            DownloadStore.removeChapter(site, galleryIdText, ch.id)
                                            pendingDelete = null
                                        }) { Text("删除") }
                                    },
                                    dismissButton = {
                                        TextButton(onClick = { pendingDelete = null }) { Text("取消") }
                                    },
                                )
                            }
                        }

                        // 下载（M2）：core 的源才有取页器，E 站/禁漫/ nhentai 不显示
                        DownloadActionBar(
                            sourceId = sourceId,
                            site = site,
                            galleryId = galleryIdText,
                            title = title,
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // 有进度就显示「續讀 N」——key 和阅读器共用 ReadProgress，
                            // 点下去阅读器自己按同一个 key 落位，这里只负责文案
                            // picacg 的 id 是 24 位十六进制，取前 60 bit 当进度/收藏的 Long；
                            // 其它源仍按数字 id 解析
                            val resumeId = if (sourceId == SourceId.PICACG) {
                                runCatching { PicacgId.toLongGid(galleryIdText) }.getOrDefault(0L)
                            } else {
                                galleryIdText.toLongOrNull() ?: 0L
                            }
                            // 多话源这里显示「当前这一话」的页数；单话源等于总页数
                            val readCount = pageRefs.size.takeIf { it > 0 } ?: pageCount
                            val resumeLabel = ReadProgress.resumeLabel(site, resumeId, readCount)
                            androidx.compose.material3.OutlinedButton(
                                onClick = {
                                    // 哔咔有两条轴，直接切换本地会把「网络收藏」藏起来，
                                    // 所以这里改成开菜单（和顶栏同一个入口）
                                    if (networkSupported) {
                                        openFavMenu()
                                    } else {
                                        localFav = LocalFavoritesStore.toggle(
                                            site = site,
                                            id = resumeId,
                                            token = galleryIdText,
                                            title = title,
                                            thumb = gallery.cover?.primaryUrl.orEmpty(),
                                            headers = gallery.cover?.headers.orEmpty(),
                                        )
                                    }
                                },
                            ) { Text(if (localFav || netFav) "已收藏" else "收藏") }
                            Button(
                                enabled = pageRefs.isNotEmpty(),
                                onClick = {
                                    if (pageRefs.isNotEmpty()) {
                                        onRead(
                                            site,
                                            resumeId,
                                            galleryIdText,
                                            title,
                                            pageRefs,
                                        )
                                    }
                                },
                            ) {
                                Text(
                                    if (resumeLabel != null) {
                                        "$resumeLabel（共 $readCount 页）"
                                    } else {
                                        "开始阅读（$readCount 页）"
                                    },
                                )
                            }
                        }

                        RelatedRow(
                            items = related,
                            onClick = { item ->
                                onOpenRelated(site, item.id, item.token, item.title)
                            },
                        )
                    }
                }
            }
        }
    }

    // 收藏菜单：本地 + 网络两条轴（哔咔才有网络那一条）
    if (favMenuOpen && networkSupported && gallery != null) {
        val favId = runCatching { PicacgId.toLongGid(galleryIdText) }.getOrDefault(0L)
        FavoriteMenu(
            localFavorited = localFav,
            networkSupported = true,
            networkLoggedIn = networkLoggedIn,
            networkSlot = if (netFav) 0 else null,
            networkBusy = netBusy,
            networkError = netError,
            onDismiss = { favMenuOpen = false },
            onToggleLocal = {
                localFav = LocalFavoritesStore.toggle(
                    site = site,
                    id = favId,
                    token = galleryIdText,
                    title = title,
                    thumb = gallery?.cover?.primaryUrl.orEmpty(),
                    headers = gallery?.cover?.headers.orEmpty(),
                )
                IosLog.append("[fav] local=$localFav id=$galleryIdText")
            },
            onSelectNetworkCategory = {},
            onRemoveNetwork = { toggleNetworkFav(false) },
            onToggleNetwork = { toggleNetworkFav(!netFav) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagSection(
    groups: List<Pair<String, List<SourceTag>>>,
    onTagClick: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        groups.forEach { (ns, tags) ->
            Text(
                text = ns,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                tags.take(60).forEach { tag ->
                    val tint = tagTint(ns)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(tint.copy(alpha = 0.16f))
                            .clickable { onTagClick(tag.name) }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(tag.name, style = MaterialTheme.typography.labelSmall, color = tint)
                    }
                }
            }
        }
    }
}

private fun tagTint(namespace: String): Color = when (namespace.lowercase()) {
    "language" -> Color(0xFF5B8DEF)
    "artist" -> Color(0xFFE0678A)
    "group" -> Color(0xFF9C6BD6)
    "parody", "series" -> Color(0xFFE39A3B)
    "character" -> Color(0xFF3FB27F)
    "female", "male" -> Color(0xFF3FB27F)
    else -> Color(0xFF7A7A7A)
}

@Composable
private fun MetaText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun MetaLine(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
