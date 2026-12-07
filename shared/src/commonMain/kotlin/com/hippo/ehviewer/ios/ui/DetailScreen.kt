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
import androidx.compose.material3.Button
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
import coil3.compose.AsyncImage
import com.hippo.ehviewer.ios.source.EhDetail
import com.hippo.ehviewer.ios.source.EhSource
import com.hippo.ehviewer.ios.source.IosRelated
import com.hippo.ehviewer.ios.source.JmSource
import com.hippo.ehviewer.ios.source.ListEntry
import com.hippo.ehviewer.ios.source.NhentaiApi
import com.hippo.ehviewer.ios.source.NhentaiCdn
import com.hippo.ehviewer.ios.source.ReadProgress
import com.hippo.ehviewer.ios.source.Site
import com.hippo.ehviewer.ios.store.Account
import com.hippo.ehviewer.ios.store.LocalFavoritesStore
import kotlinx.coroutines.launch

/**
 * 阅读器的一页。
 * - url: N 站是图片地址；E 站是阅读页地址（还需要再请求一次才能拿到原图）
 * - isPageUrl: true 表示要先解析页面
 */
data class PageRef(
    val url: String,
    val width: Int,
    val height: Int,
    val isPageUrl: Boolean = false,
    /**
     * 拉这张图必须带的请求头。hitomi 不带 `Referer: https://hitomi.la/` 一律 404，
     * 所以阅读器不能只拿 URL 去请求（见 [HeaderImage](com.hippo.ehviewer.ios.ui.HeaderImage)）。
     * E/N/禁 三个站留空即可。
     */
    val headers: Map<String, String> = emptyMap(),
    /**
     * 本地文件绝对路径（这本已经下载完时填）。
     *
     * 有它就直接读盘，不联网——`DSH_SMOKE_OFFLINE=1` 的冒烟就是靠这条证明「读的是本地文件」。
     */
    val localPath: String? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    site: Site,
    galleryId: Long,
    token: String,
    fallbackTitle: String,
    onBack: () -> Unit,
    onRead: (Site, Long, String, String, List<PageRef>) -> Unit,
    onTagClick: (String) -> Unit = {},
    onOpenRelated: (Site, Long, String, String) -> Unit = { _, _, _, _ -> },
    autoScrollToRelated: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var eh by remember { mutableStateOf<EhDetail?>(null) }
    var nh by remember { mutableStateOf<NhentaiApi.Detail?>(null) }
    var jm by remember { mutableStateOf<JmSource.Album?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    // 相关推荐：失败静默隐藏（不占位、不弹错），口径和 Android 一致
    var related by remember { mutableStateOf<List<ListEntry>>(emptyList()) }
    val scope = rememberCoroutineScope()
    var favorited by remember { mutableStateOf(false) }
    // E 站当前在哪个网络夹（0..9），null = 没在网络收藏里。nhentai 只有开关，不用这个。
    var favSlot by remember { mutableStateOf<Int?>(null) }
    // 本地收藏：趋势和网络收藏无关，详情一进来就从本地读（退出重进仍是「已收藏」）
    var localFav by remember(site, galleryId) { mutableStateOf(LocalFavoritesStore.isFavorite(site, galleryId)) }
    var favMenuOpen by remember { mutableStateOf(false) }
    var favBusy by remember { mutableStateOf(false) }

    LaunchedEffect(site, galleryId) {
        loading = true
        error = null
        runCatching {
            when (site) {
                Site.EHENTAI -> eh = EhSource.detail(galleryId, token)
                Site.NHENTAI -> {
                    NhentaiCdn.refresh()
                    nh = NhentaiApi.detail(galleryId)
                }
                Site.JMCOMIC -> jm = JmSource.album(galleryId)
                // hitomi / 绅漫 / 哔咔 不走这个页面（App 里路由到 SourceDetailScreen），
                // 这里只保证 when 穷尽
                Site.HITOMI -> Unit
                Site.HTMANGA -> Unit
                Site.PICACG -> Unit
            }
        }.onFailure { error = it.message ?: it.toString() }
        loading = false
    }

    // 相关推荐：等详情就绪再拉，E 站用画师/首个标签，nhentai 用画师/最热 tag
    LaunchedEffect(eh, nh, site, galleryId) {
        related = when {
            eh != null -> IosRelated.loadEh(eh!!)
            nh != null -> IosRelated.loadNhentai(nh!!)
            else -> emptyList()
        }
    }

    val title = eh?.item?.title ?: nh?.displayTitle ?: jm?.name?.ifBlank { fallbackTitle } ?: fallbackTitle
    val cover = eh?.item?.thumbUrl
        ?: nh?.let { NhentaiCdn.image(it.cover.path) }
        ?: jm?.let { JmSource.coverUrl(it.albumId) }
        ?: ""
    val pageCount = eh?.item?.pages ?: nh?.num_pages ?: jm?.pageCount ?: 0
    // 多话的源（禁漫）按章节记进度：阅读器拿到的 galleryId 就是章节 id，
    // 这里必须用同一个 id，否则「續讀」显示的是专辑的进度、点进去却落在别的话
    val progressId = when {
        jm != null -> jm!!.series.firstOrNull()?.chapterId?.takeIf { it > 0 } ?: jm!!.albumId
        else -> galleryId
    }
    val tagGroups: List<Pair<String, List<Pair<String, String>>>> = when {
        eh != null -> eh!!.tagGroups.map { (ns, tags) -> ns to tags.map { it.namespace to it.name } }
        nh != null -> listOf("tag" to nh!!.tags.map { it.type to it.name })
        jm != null -> listOf(
            "author" to jm!!.author.map { "author" to it },
            "tag" to jm!!.tags.map { "tag" to it },
        ).filter { it.second.isNotEmpty() }
        else -> emptyList()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                error != null -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Text("加载失败：$error", color = MaterialTheme.colorScheme.error)
                }
                else -> {
                    val scrollState = rememberScrollState()
                    // 冒烟用：相关推荐在页面最底部，截图拿不到，加载完自动滚到底
                    LaunchedEffect(related, autoScrollToRelated) {
                        if (autoScrollToRelated && related.isNotEmpty()) {
                            scrollState.animateScrollTo(scrollState.maxValue)
                        }
                    }
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(scrollState).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                    AsyncImage(
                        model = cover,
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
                        MetaChip("$pageCount 页")
                        eh?.let { d ->
                            d.size?.let { MetaChip(it) }
                            if (d.favoriteCount > 0) MetaChip("${d.favoriteCount} 收藏")
                            if (d.item.rating > 0) MetaChip("${d.item.rating.oneDecimal()} 星")
                            d.item.uploader?.let { MetaChip(it) }
                        }
                        nh?.let { d ->
                            MetaChip("${d.num_favorites} 收藏")
                            d.scanlator?.takeIf { it.isNotBlank() }?.let { MetaChip(it) }
                        }
                        jm?.let { d ->
                            if (d.authorText.isNotBlank()) MetaChip(d.authorText)
                            if (d.likes.isNotBlank()) MetaChip("${d.likes} 喜欢")
                        }
                    }

                    if (tagGroups.isNotEmpty()) {
                        TagFlow(tagGroups, onTagClick)
                    }

                    eh?.let { d ->
                        if (d.comments.isNotEmpty()) {
                            Text(
                                "评论（${d.comments.size}）",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            d.comments.forEach { c ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                                            RoundedCornerShape(10.dp),
                                        )
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            c.user.ifBlank { "匿名" },
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                        Text(
                                            if (c.score != 0) "评分 ${c.score}" else c.time,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Text(c.content, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.OutlinedButton(
                            enabled = !favBusy,
                            onClick = {
                                // E 站 / nhentai 支持网络收藏夹，弹菜单（本地与网络两条独立的轴）；
                                // 禁漫只有本地收藏，直接切换，不弹没用的菜单
                                if (site == Site.EHENTAI || site == Site.NHENTAI) {
                                    favMenuOpen = true
                                } else {
                                    localFav = LocalFavoritesStore.toggle(
                                        site = site,
                                        id = galleryId,
                                        token = token,
                                        title = title,
                                        thumb = cover,
                                    )
                                }
                            },
                        ) { Text(if (localFav || favorited || favSlot != null) "已收藏" else "收藏") }
                        val resumeLabel = ReadProgress.resumeLabel(site, progressId, pageCount)
                        Button(
                            onClick = {
                                when {
                                    eh != null -> {
                                        val pages = eh!!.previews.map {
                                            PageRef(it.pageUrl, 0, 0, isPageUrl = true)
                                        }
                                        if (pages.isNotEmpty()) {
                                            onRead(site, galleryId, token, title, pages)
                                        }
                                    }

                                    nh != null -> {
                                        val pages = nh!!.pages.map {
                                            PageRef(NhentaiCdn.image(it.path), it.width, it.height)
                                        }
                                        if (pages.isNotEmpty()) {
                                            onRead(site, galleryId, token, title, pages)
                                        }
                                    }

                                    jm != null -> {
                                        val album = jm!!
                                        scope.launch {
                                            // 多话本取第一话，单话本直接用专辑 id 当章节 id
                                            val chapterId =
                                                album.series.firstOrNull()?.chapterId
                                                    ?: album.albumId
                                            runCatching { JmSource.chapter(chapterId) }
                                                .onSuccess { cp ->
                                                    val refs = cp.images.map { file ->
                                                        PageRef(
                                                            JmSource.imageUrl(chapterId, file),
                                                            0,
                                                            0,
                                                        )
                                                    }
                                                    if (refs.isNotEmpty()) {
                                                        onRead(site, chapterId, chapterId.toString(), album.name, refs)
                                                    } else {
                                                        error = "这一话没有图片"
                                                    }
                                                }
                                                .onFailure {
                                                    error = it.message ?: it.toString()
                                                }
                                        }
                                    }
                                }
                            },
                        ) {
                            Text(
                                if (resumeLabel != null) {
                                    "$resumeLabel（共 $pageCount 页）"
                                } else {
                                    "开始阅读（$pageCount 页）"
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

        // 收藏菜单：E 站 / nhentai 才有网络收藏这一轴（禁漫走直切本地，不弹这个）
        if (favMenuOpen) {
            val networkLoggedIn = when (site) {
                Site.EHENTAI -> Account.isEhLoggedIn()
                Site.NHENTAI -> Account.isNhentaiLoggedIn()
                else -> false
            }
            // 打开菜单时拉一次「现在在哪个夹」。失败就当成没收藏，菜单照样能选
            // （读不到只影响有没有 ✓ 和要不要显示「移出」，不影响加入/换夹）。
            LaunchedEffect(favMenuOpen, site, galleryId) {
                if (site == Site.EHENTAI && networkLoggedIn) {
                    runCatching { EhSource.favoriteSlot(galleryId, token) }
                        .onSuccess { favSlot = it }
                }
            }
            FavoriteMenu(
                localFavorited = localFav,
                networkSupported = site == Site.EHENTAI || site == Site.NHENTAI,
                networkLoggedIn = networkLoggedIn,
                // E 站 10 个夹；nhentai 传空列表，退回单行开关
                networkSlot = when (site) {
                    Site.EHENTAI -> favSlot
                    Site.NHENTAI -> if (favorited) 0 else null
                    else -> null
                },
                categories = if (site == Site.EHENTAI) EhSource.favCategoryNames else emptyList(),
                networkBusy = favBusy,
                onDismiss = { favMenuOpen = false },
                onToggleLocal = {
                    favMenuOpen = false
                    localFav = LocalFavoritesStore.toggle(
                        site = site,
                        id = galleryId,
                        token = token,
                        title = title,
                        thumb = cover,
                    )
                },
                // E 站点某个夹：加入或换夹都是同一次 addfav
                onSelectNetworkCategory = { slot ->
                    favMenuOpen = false
                    favBusy = true
                    scope.launch {
                        runCatching { EhSource.modifyFavorite(galleryId, token, slot) }
                            .onSuccess { ok ->
                                if (ok) {
                                    favSlot = slot
                                    error = null
                                } else {
                                    error = "网络收藏失败，先登录"
                                }
                            }
                            .onFailure { error = it.message ?: it.toString() }
                        favBusy = false
                    }
                },
                onRemoveNetwork = {
                    favMenuOpen = false
                    favBusy = true
                    scope.launch {
                        runCatching {
                            when (site) {
                                Site.EHENTAI -> EhSource.removeFavorite(galleryId, token)
                                Site.NHENTAI -> NhentaiApi.setFavorite(galleryId, false)
                                else -> false
                            }
                        }.onSuccess { ok ->
                            if (ok) {
                                if (site == Site.EHENTAI) favSlot = null else favorited = false
                                error = null
                            } else {
                                error = "移出失败，先登录"
                            }
                        }.onFailure { error = it.message ?: it.toString() }
                        favBusy = false
                    }
                },
                // nhentai 没有夹，走这个开关
                onToggleNetwork = if (site == Site.NHENTAI) {
                    {
                        favMenuOpen = false
                        favBusy = true
                        scope.launch {
                            runCatching { NhentaiApi.setFavorite(galleryId, !favorited) }
                                .onSuccess { ok ->
                                    if (ok) {
                                        favorited = !favorited
                                        error = null
                                    } else {
                                        error = "网络收藏失败，先登录"
                                    }
                                }
                                .onFailure { error = it.message ?: it.toString() }
                            favBusy = false
                        }
                    }
                } else {
                    null
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagFlow(
    groups: List<Pair<String, List<Pair<String, String>>>>,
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
                tags.take(40).forEach { (t, name) -> TagPill(t, name) { onTagClick(name) } }
            }
        }
    }
}

@Composable
private fun MetaChip(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun TagPill(type: String, name: String, onClick: () -> Unit = {}) {
    val bg = when (type.lowercase()) {
        "language" -> Color(0xFF5B8DEF)
        "artist" -> Color(0xFFE0678A)
        "group" -> Color(0xFF9C6BD6)
        "parody" -> Color(0xFFE39A3B)
        "character" -> Color(0xFF3FB27F)
        "female", "male" -> Color(0xFF3FB27F)
        else -> Color(0xFF7A7A7A)
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(bg.copy(alpha = 0.16f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(text = name, style = MaterialTheme.typography.labelSmall, color = bg)
    }
}

internal fun Float.oneDecimal(): String {
    val i = (this * 10).toInt()
    return "${i / 10}.${i % 10}"
}
