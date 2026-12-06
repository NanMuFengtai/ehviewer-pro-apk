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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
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
import com.hippo.ehviewer.picacg.PicacgHistory
import com.hippo.ehviewer.picacg.picacgGalleryEntity
import com.hippo.ehviewer.ui.DrawerHandle
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.destinations.PicacgDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.ReaderScreenDestination
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.hippo.ehviewer.ui.reader.ReaderScreenArgs
import com.hippo.ehviewer.ui.startDownload
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.launch

/**
 * 哔咔详情页（内测）：封面 / 标题 / 作者 / 页数 / 标签 / 简介 + **章节列表**。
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

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(text = "哔咔 · 内测", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { NavigationIcon() },
            )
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
                    onRead = { chapter, page ->
                        navigator.navigate(
                            ReaderScreenDestination(ReaderScreenArgs.Picacg(detail.gallery.id, chapter, page)),
                        )
                    },
                    onOpenRelated = { relatedId ->
                        navigator.navigate(PicacgDetailScreenDestination(relatedId))
                    },
                    onDownload = {
                        val entity = runCatching { picacgGalleryEntity(detail) }
                        entity.fold(
                            onSuccess = { launchUI { startDownload(false, it) } },
                            onFailure = { tip = it.message ?: "这本暂时不能下载" },
                        )
                    },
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
    onRead: (chapter: String, page: Int) -> Unit,
    onOpenRelated: (String) -> Unit,
    onDownload: () -> Unit,
) {
    val gallery = detail.gallery
    val chapters = detail.chapters
    val firstChapter = chapters.firstOrNull()

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item {
            Row(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                PicacgImage(
                    image = gallery.cover,
                    modifier = Modifier
                        .width(140.dp)
                        .aspectRatio(0.72f)
                        .clip(MaterialTheme.shapes.medium),
                )
                Spacer(Modifier.width(14.dp))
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
                Button(
                    onClick = {
                        val chapter = firstChapter?.id ?: "1"
                        onRead(chapter, progressOf(chapter))
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(text = "开始阅读")
                }
                // 一本一任务：整本（所有话）交给下载器，每话落一个子目录
                OutlinedButton(onClick = onDownload, modifier = Modifier.weight(1f)) {
                    Text(text = "下载本子")
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (chapters.isNotEmpty()) {
            item {
                Text(
                    text = "章節",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
            items(chapters, key = { it.id }) { chapter ->
                ChapterRow(chapter = chapter, progress = progressOf(chapter.id)) {
                    onRead(chapter.id, progressOf(chapter.id))
                }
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
private fun ChapterRow(chapter: SourceChapter, progress: Int, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.fillMaxWidth(0.7f)) {
            Text(text = chapter.title.ifBlank { "第 ${chapter.index + 1} 話" }, style = MaterialTheme.typography.bodyMedium)
            chapter.pageCount?.let {
                Text(
                    text = "$it 页",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (progress > 0) {
            Text(
                text = "读到 ${progress + 1} 页",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
