package com.hippo.ehviewer.ui.screen.hitomi

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.SourceTag
import com.ehviewer.core.util.launchUI
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.download.source.sourceGalleryEntity
import com.hippo.ehviewer.ui.DrawerHandle
import com.hippo.ehviewer.ui.LocalSnackBarHostState
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.destinations.HitomiDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.HitomiListScreenDestination
import com.hippo.ehviewer.ui.destinations.ReaderScreenDestination
import com.hippo.ehviewer.ui.reader.ReaderScreenArgs
import com.hippo.ehviewer.ui.screen.detail.DetailContentPadding
import com.hippo.ehviewer.ui.screen.detail.DetailStyle
import com.hippo.ehviewer.ui.screen.detail.DetailTopBar
import com.hippo.ehviewer.ui.startDownload
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.HitomiDetailScreen(
    args: HitomiDetailArgs,
    navigator: DestinationsNavigator,
    vm: HitomiDetailViewModel = viewModel { HitomiDetailViewModel(args.id) },
) = Screen(navigator) {
    DrawerHandle(true)
    LaunchedEffect(Unit) { vm.ensureLoaded() }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackBarHostState.current
    val detail = vm.detail
    val error = vm.error
    // 进度走 Room 的 Flow：从阅读器退回来按钮立刻变「续读 N」，不用重新拉详情
    val gid = remember(args.id) { args.id.toLongOrNull() }
    val savedPage by remember(gid) {
        if (gid == null) flowOf(0) else EhDB.getReadProgressFlow(SiteKey.HITOMI, gid)
    }.collectAsState(0)
    val pageCount = detail?.pages?.size ?: 0
    val startPage = savedPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))

    Scaffold(
        topBar = { DetailTopBar(title = detail?.gallery?.title ?: "hitomi", onBack = { navigator.popBackStack() }) },
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            when {
                detail == null && vm.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                detail == null && error != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = error,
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
                detail != null -> HitomiDetailContent(
                    detail = detail,
                    related = vm.related,
                    onOpenGallery = { id -> navigator.navigate(HitomiDetailScreenDestination(HitomiDetailArgs(id))) },
                    onTag = { tag -> navigateTag(navigator, tag) },
                    onRead = { page ->
                        if (detail.gallery.hasVideo) {
                            scope.launch { snackbar.showSnackbar("视频画廊，本批不支持播放") }
                        } else {
                            navigator.navigate(ReaderScreenDestination(ReaderScreenArgs.Hitomi(args.id, page)))
                        }
                    },
                    onUnsupported = { what ->
                        scope.launch { snackbar.showSnackbar(what) }
                    },
                    onDownload = {
                        val entity = sourceGalleryEntity(SiteKey.HITOMI, detail.gallery, detail.pages.size)
                        if (entity == null) {
                            scope.launch { snackbar.showSnackbar("这本的 id 不是数字，暂时不能下载") }
                        } else {
                            launchUI { startDownload(false, entity) }
                        }
                    },
                    startPage = startPage,
                )
            }
        }
    }
}

private fun navigateTag(navigator: DestinationsNavigator, tag: SourceTag) {
    navigator.navigate(
        HitomiListScreenDestination(
            HitomiListArgs(
                mode = HITOMI_MODE_TAGS,
                tagNamespace = tag.namespace,
                tagName = tag.name,
            ),
        ),
    )
}

@Composable
private fun HitomiDetailContent(
    detail: SourceGalleryDetail,
    related: List<SourceGallery>,
    onOpenGallery: (String) -> Unit,
    onTag: (SourceTag) -> Unit,
    onRead: (Int) -> Unit,
    onUnsupported: (String) -> Unit,
    onDownload: () -> Unit,
    startPage: Int,
) {
    val gallery = detail.gallery
    LazyColumn(
        contentPadding = DetailContentPadding,
        verticalArrangement = Arrangement.spacedBy(DetailStyle.blockGap),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "header") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HitomiCover(
                    image = gallery.cover,
                    modifier = Modifier
                        .width(116.dp)
                        .aspectRatio(0.72f)
                        .clip(MaterialTheme.shapes.medium),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = gallery.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (detail.artists.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "作者：${detail.artists.joinToString(" / ")}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "${gallery.pageCount} 页",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "#${gallery.id}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        gallery.language?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        gallery.kind?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        if (gallery.hasVideo) {
            item(key = "video") {
                Text(
                    text = "视频画廊：本批只展示信息，不支持播放。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item(key = "actions") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onDownload,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(text = "下载")
                }
                OutlinedButton(
                    onClick = { onUnsupported("hitomi 没有账号体系，暂时不能收藏") },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(text = "收藏")
                }
                Button(
                    onClick = { onRead(startPage) },
                    enabled = detail.pages.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(),
                ) {
                    Text(text = if (startPage > 0) "续读 ${startPage + 1}" else "阅读")
                }
            }
        }

        val grouped = gallery.tags.groupBy { it.namespace }
        if (grouped.isNotEmpty()) {
            item(key = "tags-title") {
                Text(
                    text = "标签",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            grouped.forEach { (namespace, tags) ->
                item(key = "tags-$namespace") {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        TagPill(text = namespace, container = MaterialTheme.colorScheme.primaryContainer)
                        FlowRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            tags.forEach { tag ->
                                TagPill(
                                    text = tag.name,
                                    container = MaterialTheme.colorScheme.tertiaryContainer,
                                    onClick = { onTag(tag) },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (detail.relatedIds.isNotEmpty() && related.isNotEmpty()) {
            item(key = "related-title") {
                Text(
                    text = "相关推薦",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            item(key = "related") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(related, key = { it.id }) { item ->
                        Column(
                            modifier = Modifier
                                .width(104.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .clickable { onOpenGallery(item.id) },
                        ) {
                            HitomiCover(
                                image = item.cover,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(0.72f)
                                    .clip(MaterialTheme.shapes.medium),
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TagPill(
    text: String,
    container: androidx.compose.ui.graphics.Color,
    onClick: (() -> Unit)? = null,
) {
    Box(
        modifier = Modifier
            .clip(MaterialTheme.shapes.large)
            .background(container)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Text(text = text, style = MaterialTheme.typography.labelMedium)
    }
}
