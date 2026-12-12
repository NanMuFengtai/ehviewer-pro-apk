package com.hippo.ehviewer.ui.screen.htmanga

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.util.launchUI
import com.hippo.ehviewer.download.source.sourceGalleryEntity
import com.hippo.ehviewer.ui.DrawerHandle
import com.hippo.ehviewer.ui.LocalSnackBarHostState
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.destinations.ReaderScreenDestination
import com.hippo.ehviewer.ui.reader.ReaderScreenArgs
import com.hippo.ehviewer.ui.screen.detail.DetailStyle
import com.hippo.ehviewer.ui.screen.detail.DetailTopBar
import com.hippo.ehviewer.ui.screen.detail.detailContentPadding
import com.hippo.ehviewer.ui.startDownload
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.launch

@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.HtmangaDetailScreen(
    args: HtmangaDetailArgs,
    navigator: DestinationsNavigator,
    vm: HtmangaDetailViewModel = viewModel { HtmangaDetailViewModel(args.id) },
) = Screen(navigator) {
    DrawerHandle(true)
    LaunchedEffect(Unit) { vm.ensureLoaded() }
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackBarHostState.current
    val detail = vm.detail
    val error = vm.error

    Scaffold(
        topBar = { DetailTopBar(title = detail?.gallery?.title ?: "绅士漫画", onBack = { navigator.popBackStack() }) },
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
                detail != null -> HtmangaDetailContent(
                    detail = detail,
                    onRead = { page ->
                        navigator.navigate(ReaderScreenDestination(ReaderScreenArgs.Htmanga(args.id, page)))
                    },
                    onDownload = {
                        val entity = sourceGalleryEntity(SiteKey.HTMANGA, detail.gallery, detail.pages.size)
                        if (entity == null) {
                            scope.launch { snackbar.showSnackbar("这本的 id 不是数字，暂时不能下载") }
                        } else {
                            launchUI { startDownload(false, entity) }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun HtmangaDetailContent(
    detail: SourceGalleryDetail,
    onRead: (Int) -> Unit,
    onDownload: () -> Unit,
) {
    val gallery = detail.gallery
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .detailContentPadding(),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            HtmangaCover(
                image = gallery.cover,
                modifier = Modifier
                    .width(DetailStyle.coverWidth)
                    .aspectRatio(0.72f)
                    .clip(RoundedCornerShape(12.dp)),
            )
            Spacer(Modifier.width(DetailStyle.coverGap))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = gallery.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = buildString {
                        append(detail.pages.size)
                        append("P")
                        val kind = gallery.kind
                        if (!kind.isNullOrBlank()) {
                            append(" · ")
                            append(kind)
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val uploader = detail.uploader
                if (!uploader.isNullOrBlank()) {
                    Text(
                        text = "上傳者：$uploader",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = onDownload,
                modifier = Modifier.weight(1f),
            ) {
                Text(text = "下载")
            }
            Button(
                onClick = { onRead(0) },
                modifier = Modifier.weight(2f),
            ) {
                Text(text = "开始阅读")
            }
        }

        if (gallery.tags.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                gallery.tags.forEach { tag ->
                    Text(
                        text = tag.name,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.secondaryContainer)
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}
