package com.hippo.ehviewer.ui.screen.picacg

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ehviewer.core.source.SourceChapter
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.util.launchUI
import com.hippo.ehviewer.picacg.PicacgChapterDownload
import com.hippo.ehviewer.picacg.PicacgChapterRequest
import com.hippo.ehviewer.picacg.PicacgHistory
import com.hippo.ehviewer.picacg.PicacgRepository
import com.hippo.ehviewer.picacg.continuePoint
import com.hippo.ehviewer.picacg.picacgGalleryEntity
import com.hippo.ehviewer.ui.DrawerHandle
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.destinations.PicacgDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.ReaderScreenDestination
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.hippo.ehviewer.ui.reader.ReaderScreenArgs
import com.hippo.ehviewer.ui.screen.detail.DetailStyle
import com.hippo.ehviewer.ui.screen.detail.DetailTopBar
import com.hippo.ehviewer.ui.startDownload
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 哔咔详情页：封面 / 标题 / 作者 / 页数 / 标签 / 简介 + **章节列表**。
 *
 * 哔咔是一本书多话，所以「阅读」不是一步直达：先选话，或者点「开始阅读」从第一话继续。
 * 进度按 (本子 id, 话) 存在 [PicacgHistory] 里，每一话各自记得自己读到哪。
 */
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.PicacgDetailScreen(
    navigator: DestinationsNavigator,
    id: String,
    vm: PicacgDetailViewModel = viewModel { PicacgDetailViewModel(id) },
) = Screen(navigator) {
    DrawerHandle(true)

    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var tip by remember { mutableStateOf<String?>(null) }
    // 点「已下载 N 页」先确认，别一键就把图删了
    var deleteTarget by remember { mutableStateOf<String?>(null) }
    var favMenuOpen by remember { mutableStateOf(false) }

    LaunchedEffect(tip) {
        tip?.let {
            snackbarHostState.showSnackbar(it)
            tip = null
        }
    }

    LaunchedEffect(Unit) {
        PicacgHistory.load()
        vm.ensureLoaded()
    }

    LaunchedEffect(vm.detail) {
        if (vm.detail != null) vm.refreshFavoriteState()
    }

    LaunchedEffect(vm.favMessage) {
        vm.favMessage?.let {
            snackbarHostState.showSnackbar(it)
            vm.favMessage = null
        }
    }

    // 下载是后台任务：入队后立刻返回，页表也是一话下完才写清单。
    // 刷一次基本刷不到，所以隔一会儿刷几次（假数据几秒下完；真站慢时也能看到「已下载 x/y 页」）。
    fun watchChapterDownloads() {
        scope.launch {
            repeat(6) {
                delay(1500)
                vm.refreshChapterDownloads()
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            DetailTopBar(title = "哔咔", onBack = { navigator.popBackStack() }) {
                TextButton(onClick = { favMenuOpen = true }) {
                    Text(
                        text = if (vm.localFavorited || vm.networkFavorited == true) "已收藏" else "收藏",
                    )
                }
            }
        },
    ) { paddingValues ->
        val detail = vm.detail
        Box(modifier = Modifier.padding(paddingValues).fillMaxSize()) {
            when {
                detail == null && vm.loading -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator() }
                detail == null && vm.error != null -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = vm.error.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "重试",
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.small)
                                .clickable { vm.load() }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                detail != null -> PicacgDetailContent(
                    detail = detail,
                    related = vm.related,
                    progressOf = { chapter -> PicacgHistory.progressOf(detail.gallery.id, chapter) },
                    latestChapter = PicacgHistory.latestChapter(detail.gallery.id),
                    onRead = { chapter, page ->
                        navigator.navigate(
                            ReaderScreenDestination(ReaderScreenArgs.Picacg(detail.gallery.id, chapter, page)),
                        )
                    },
                    onOpenRelated = { relatedId ->
                        navigator.navigate(PicacgDetailScreenDestination(relatedId))
                    },
                    onDownload = {
                        // 整本下载要把之前的「只下某一话」撤掉，否则会接着上一话
                        PicacgChapterRequest.clear(detail.gallery.id)
                        val entity = runCatching { picacgGalleryEntity(detail) }
                        entity.fold(
                            onSuccess = {
                                launchUI {
                                    startDownload(false, it)
                                    watchChapterDownloads()
                                }
                            },
                            onFailure = { tip = it.message ?: "这本暂时不能下载" },
                        )
                    },
                    chapterDownloads = vm.chapterDownloads,
                    onDownloadChapter = { chapter ->
                        // runner 不收章节参数，取页器在 plan() 里读这个一次性选择
                        PicacgChapterRequest.set(detail.gallery.id, chapter)
                        val entity = runCatching { picacgGalleryEntity(detail) }
                        entity.fold(
                            onSuccess = {
                                launchUI {
                                    startDownload(false, it)
                                    watchChapterDownloads()
                                }
                            },
                            onFailure = { tip = it.message ?: "这本暂时不能下载" },
                        )
                    },
                    onDeleteChapter = { chapter -> deleteTarget = chapter },
                )
            }
            // 收藏菜单：本地 / 网络两条轴，和 E 站一致；哔咔没有夹子，网络侧就是一个开关
            if (favMenuOpen) {
                val signedIn = PicacgRepository.signedIn()
                AlertDialog(
                    onDismissRequest = { favMenuOpen = false },
                    title = { Text(text = "收藏") },
                    text = {
                        Column {
                            Text(
                                text = if (vm.localFavorited) "本地收藏 ✓" else "本地收藏",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !vm.favBusy) {
                                        scope.launch { vm.toggleLocalFavorite() }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 14.dp),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            HorizontalDivider()
                            val networkLabel = when {
                                !signedIn -> "网络收藏（需登录）"
                                vm.networkFavorited == true -> "移出网络收藏 ✓"
                                else -> "加入网络收藏"
                            }
                            Text(
                                text = networkLabel,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = signedIn && !vm.favBusy) {
                                        scope.launch { vm.toggleNetworkFavorite() }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 14.dp),
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (signedIn) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            if (!signedIn) {
                                Text(
                                    text = "哔咔网络收藏需要登录，当前只切换本地收藏",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                )
                            }
                        }
                    },
                    confirmButton = { TextButton(onClick = { favMenuOpen = false }) { Text(text = "关闭") } },
                )
            }

            // 删除确认放在 when 外面：when 是 -> 表达式形式，分支里跟不了第二条语句
            deleteTarget?.let { chapter ->
                val chapterTitle = vm.detail?.chapters?.firstOrNull { it.id == chapter }?.title ?: "第 $chapter 话"
                AlertDialog(
                    onDismissRequest = { deleteTarget = null },
                    title = { Text(text = "删除这一话？") },
                    text = { Text(text = "$chapterTitle 下载的图片会从本地删掉，站点上的收藏不受影响。") },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                deleteTarget = null
                                scope.launch {
                                    val left = vm.deleteChapter(chapter)
                                    tip = if (left == 0) "已删除，整本下载记录也撤掉了" else "已删除这一话"
                                }
                            },
                        ) { Text(text = "删除") }
                    },
                    dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text(text = "取消") } },
                )
            }
        }
    }
}

@Composable
private fun PicacgDetailContent(
    detail: SourceGalleryDetail,
    related: List<SourceGallery>,
    progressOf: (String) -> Int,
    latestChapter: String?,
    onRead: (chapter: String, page: Int) -> Unit,
    onOpenRelated: (String) -> Unit,
    onDownload: () -> Unit,
    chapterDownloads: Map<String, PicacgChapterDownload>,
    onDownloadChapter: (chapter: String) -> Unit,
    onDeleteChapter: (chapter: String) -> Unit,
) {
    val gallery = detail.gallery
    val chapters = detail.chapters
    val firstChapter = chapters.firstOrNull()

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = DetailStyle.horizontal, vertical = DetailStyle.top)) {
                PicacgImage(
                    image = gallery.cover,
                    modifier = Modifier
                        .width(DetailStyle.coverWidth)
                        .aspectRatio(0.72f)
                        .clip(MaterialTheme.shapes.medium),
                )
                Spacer(Modifier.width(DetailStyle.coverGap))
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(text = gallery.title, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = gallery.subtitle.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = buildString {
                            append(gallery.pageCount)
                            append(" 页")
                            if (chapters.isNotEmpty()) {
                                append(" · ")
                                append(chapters.size)
                                append(" 话")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = gallery.tags.joinToString("  ") { it.name },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 主按钮按「最近读过的那一话」续读，不再固定回第一话
                val resume = continuePoint(
                    chapterIds = chapters.map { it.id },
                    latestChapter = latestChapter,
                    progressOf = progressOf,
                )
                // 一本一任务：整本（所有话）交给下载器，每话落一个子目录
                OutlinedButton(onClick = onDownload, modifier = Modifier.weight(1f)) {
                    Text(text = "下载本子")
                }
                Button(
                    onClick = {
                        if (resume != null) {
                            onRead(resume.chapterId, resume.page)
                        } else {
                            val chapter = firstChapter?.id ?: "1"
                            onRead(chapter, 0)
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = when {
                            resume == null -> "开始阅读"
                            resume.resumable -> "续读 第 ${resume.chapterNumber} 话 · 第 ${resume.page + 1} 页"
                            else -> "开始阅读"
                        },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (chapters.isNotEmpty()) {
            item {
                Text(
                    text = "章节",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
            items(chapters, key = { it.id }) { chapter ->
                ChapterRow(
                    chapter = chapter,
                    progress = progressOf(chapter.id),
                    download = chapterDownloads[chapter.id],
                    onRead = { onRead(chapter.id, progressOf(chapter.id)) },
                    onDownload = { onDownloadChapter(chapter.id) },
                    onDelete = { onDeleteChapter(chapter.id) },
                )
            }
        }

        item {
            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Text(
                text = "相关推荐",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }

        item {
            if (related.isEmpty()) {
                Text(
                    text = "暂无相关推荐",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            } else {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(related, key = { it.id }) { gallery ->
                        RelatedCard(gallery) { onOpenRelated(gallery.id) }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}

/** 相关推荐卡片：和 E 站/nhentai 详情页底部那一行长得一样（封面 + 两行标题）。 */
@Composable
private fun RelatedCard(gallery: SourceGallery, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(108.dp)
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick),
    ) {
        PicacgImage(
            image = gallery.cover,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .clip(MaterialTheme.shapes.medium),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = gallery.title,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ChapterRow(
    chapter: SourceChapter,
    progress: Int,
    download: PicacgChapterDownload?,
    onRead: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onRead)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = chapter.title.ifBlank { "第 ${chapter.index + 1} 话" }, style = MaterialTheme.typography.bodyMedium)
            chapter.pageCount?.let {
                Text(
                    text = "$it 页",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            // 三态：整话下完 → 可点删除；下了一半 → 显示进度、点了继续；没下过 → 下载
            val label = when {
                download?.complete == true -> "已下载 ${download.downloaded} 页"
                download != null -> "已下载 ${download.downloaded}/${download.total} 页"
                else -> "下载"
            }
            val done = download?.complete == true
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (done || download == null) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier
                    .clip(MaterialTheme.shapes.small)
                    .clickable(onClick = if (done) onDelete else onDownload)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
            if (progress > 0) {
                Text(
                    text = "读到 ${progress + 1} 页",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
