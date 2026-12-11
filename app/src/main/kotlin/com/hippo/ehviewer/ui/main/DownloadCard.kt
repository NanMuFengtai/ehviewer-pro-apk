package com.hippo.ehviewer.ui.main

import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.ShapeDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.ui.component.CrystalCard
import com.ehviewer.core.ui.component.GalleryListCardRating
import com.ehviewer.core.ui.util.TransitionsVisibilityScope
import com.ehviewer.core.ui.util.listThumbGenerator
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.source.DownloadChapterSummary
import com.hippo.ehviewer.download.source.DownloadChapters
import com.hippo.ehviewer.util.FileUtils

@Composable
context(_: SharedTransitionScope, _: TransitionsVisibilityScope)
fun DownloadCard(
    onClick: () -> Unit,
    onThumbClick: () -> Unit,
    onLongClick: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    info: DownloadInfo,
    selectMode: Boolean,
    showProgress: Boolean,
    /** 章节表里点一话：参数是该话的章节 id（清单里的 chapterId），由调用方进阅读器。 */
    onOpenChapter: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) = CrystalCard(modifier = modifier, onClick = onClick, onLongClick = onLongClick, interactionSource = interactionSource) {
    // 帧打点（debug only）：卡片组合次数是判断「重组风暴」的直接判据
    SideEffect { com.hippo.ehviewer.util.FrameJankProbe.cardComposed() }
    Row {
        val thumb = remember {
            movableContentOf<DownloadInfo> {
                with(listThumbGenerator) {
                    EhAsyncCropThumb(
                        key = it,
                        modifier = Modifier.aspectRatio(DEFAULT_RATIO).fillMaxSize(),
                    )
                }
            }
        }
        // 封面是卡里**第二个**可点击区域：原来它只有 onClick，长按会被这个内层 Card 吃掉、
        // 传不到外层 CrystalCard 的 onLongClick —— 而封面正是卡片上最大的一块，
        // 于是「长按卡片进多选」在列表视图里基本进不去。这里把长按一起转给外层。
        // 选择态里也保留 onClick（走 onThumbClick），否则点封面是一块死区。
        // 这个 material3 版本的 Card 没有 onLongClick 重载，用 combinedClickable 挂上去
        Card(
            modifier = Modifier.combinedClickable(
                onClick = onThumbClick,
                onLongClick = onLongClick,
            ),
        ) {
            thumb(info)
        }
        val stateFailed = stringResource(R.string.download_state_failed)
        val stateFailed2 = stringResource(R.string.download_state_failed_2, info.legacy)
        val downloadState by DownloadManager.collectDownloadState(info.site, info.gid)
        val archiving = DownloadManager.updatedDownloadInfo(info) { archiving }
        // 多话本：章节信息从各话目录的 pages.json 读（纯本地，断网/飞行模式也显示）。
        // 单话源的清单在书名目录根上、没有话目录，这里给 null，卡片保持原来的「6P」。
        // 页数会随「删掉某一话」这种外部改动变化：从 notifyFlow 读，变化时连带重扫章节
        val pagesNow = DownloadManager.updatedDownloadInfo(info) { pages }
        // 单独订阅 finished：启动对账（DownloadPageReconcile）把它从 0 改成 18 时，
        // 只有订阅了这个字段，卡片才会立刻从「未启动」变「已暂停」——
        // 之前只订阅 pages，要退出再进才看得到
        val finishedNow = DownloadManager.updatedDownloadInfo(info) { finished }
        val chapterSummary by produceState<DownloadChapterSummary?>(null, info.site, info.gid, info.dirname, info.state, pagesNow) {
            value = runCatching { DownloadChapters.of(info) }.getOrNull()
        }
        var showChapterList by remember { mutableStateOf(false) }
        Column(modifier = Modifier.padding(start = 8.dp, top = 2.dp, end = 4.dp)) {
            Text(
                text = EhUtils.getSuitableTitle(info),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(modifier = Modifier.weight(1f))
            if (downloadState != DownloadInfo.STATE_DOWNLOAD) {
                val stateText = when (downloadState) {
                    // 停下来但有进度 = 已暂停（带进度）：抽空/杀进程后不能显示成「未启动」，
                    // 那样用户会以为这本书从来没下过
                    DownloadInfo.STATE_NONE -> {
                        val paused = downloadPausedProgress(downloadState, finishedNow, info.pages)
                        if (paused != null) {
                            "${stringResource(R.string.download_state_paused)} · ${paused.finished}/${paused.pages}"
                        } else {
                            stringResource(R.string.download_state_none)
                        }
                    }
                    DownloadInfo.STATE_WAIT -> stringResource(R.string.download_state_wait)
                    DownloadInfo.STATE_FAILED -> when {
                        info.archiveFailed -> stringResource(R.string.download_state_archive_failed)
                        info.legacy > 0 -> stateFailed2
                        else -> stateFailed
                    }
                    DownloadInfo.STATE_FINISH -> {
                        val pageText = if (showProgress) {
                            val readProgress by remember { EhDB.getReadProgressFlow(info.site, info.gid) }.collectAsState(0)
                            if (readProgress > 0) "${readProgress + 1}/${info.pages}P" else "${info.pages}P"
                        } else {
                            "${pagesNow}P"
                        }
                        // 多话本多给一眼「几话」，每话页数点这个位置看
                        chapterSummary?.let { "${it.chapterCount} 话 · $pageText" } ?: pageText
                    }
                    else -> null // The item has been removed and this will be disposed soon
                }
                ProvideTextStyle(MaterialTheme.typography.labelLarge) {
                    Row {
                        Text(
                            text = info.uploader.orEmpty(),
                            modifier = Modifier.alignByBaseline().alpha(if (info.disowned) 0.5f else 1f),
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = stateText.orEmpty(),
                            modifier = Modifier
                                .alignByBaseline()
                                .clickable(
                                    enabled = chapterSummary != null && !selectMode,
                                    onClick = { showChapterList = true },
                                ),
                        )
                    }
                }
            } else if (archiving) {
                Text(stringResource(R.string.download_state_archiving), style = MaterialTheme.typography.labelMedium)
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                var total by remember { mutableIntStateOf(info.total) }
                var finished by remember { mutableIntStateOf(info.finished) }
                var speed by remember { mutableLongStateOf(info.speed) }
                DownloadManager.updatedDownloadInfo(info) {
                    total = this.total
                    finished = this.finished
                    speed = this.speed
                }
                ProvideTextStyle(MaterialTheme.typography.labelMedium) {
                    if (total <= 0 || finished < 0) {
                        LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        Row {
                            Text(text = "$finished/$total")
                            Spacer(modifier = Modifier.weight(1f))
                            Text(text = FileUtils.humanReadableByteCount(speed.coerceAtLeast(0)) + "/S")
                        }
                        LinearWavyProgressIndicator(
                            progress = { finished.toFloat() / total.toFloat() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            Row {
                Column {
                    // Place the rating near the uploader text as there's more visual space
                    GalleryListCardRating(rating = info.rating, modifier = Modifier.padding(top = 1.dp, bottom = 3.dp))
                    // 分类位对非 E 站显示站点名：picacg 的 category 是 0，套 E 站分类枚举会显示 UNKNOWN
                    val isEh = info.site == SiteKey.EH
                    val categoryColor = if (isEh) EhUtils.getCategoryColor(info.category) else MaterialTheme.colorScheme.secondaryContainer
                    val categoryText = if (isEh) EhUtils.getCategory(info.category).uppercase() else siteLabel(info.site)
                    Text(
                        text = categoryText,
                        modifier = Modifier.clip(ShapeDefaults.Small).background(categoryColor).padding(vertical = 2.dp, horizontal = 8.dp),
                        color = if (isEh) EhUtils.getCategoryTextColor(categoryColor) else MaterialTheme.colorScheme.onSecondaryContainer,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                val running = downloadState == DownloadInfo.STATE_WAIT || downloadState == DownloadInfo.STATE_DOWNLOAD
                val icon = when (downloadState) {
                    DownloadInfo.STATE_WAIT, DownloadInfo.STATE_DOWNLOAD -> Icons.Default.Pause
                    DownloadInfo.STATE_FINISH -> Icons.Default.DownloadDone
                    else -> Icons.Default.PlayArrow
                }
                if (selectMode) {
                    Box(modifier = Modifier.offset(4.dp).minimumInteractiveComponentSize()) {
                        Icon(imageVector = icon, contentDescription = null)
                    }
                } else {
                    IconButton(onClick = if (running) onStop else onStart, modifier = Modifier.offset(4.dp)) {
                        Icon(imageVector = icon, contentDescription = null)
                    }
                }
            }
        }
        if (showChapterList) {
            chapterSummary?.let { summary ->
                DownloadChaptersDialog(
                    summary = summary,
                    onDismiss = { showChapterList = false },
                    onOpenChapter = if (selectMode) null else onOpenChapter,
                )
            }
        }
    }
}

/** 多话本的章节表：每话名字 + 本地页数，全部来自下载目录里的清单。 */
@Composable
private fun DownloadChaptersDialog(
    summary: DownloadChapterSummary,
    onDismiss: () -> Unit,
    onOpenChapter: ((String) -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("知道了") }
        },
        title = {
            Text("章节 · ${summary.chapterCount} 话 · 共 ${summary.totalPages} 页")
        },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                summary.chapters.forEachIndexed { index, chapter ->
                    val chapterId = chapter.id
                    Text(
                        text = "${index + 1}. ${chapter.title} — ${chapter.pages} 页",
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            // 点一下直接进那一话的第 1 页；没有章节 id 的老目录不响应
                            .clickable(enabled = chapterId != null && onOpenChapter != null) {
                                if (chapterId != null) {
                                    onDismiss()
                                    onOpenChapter?.invoke(chapterId)
                                }
                            }
                            .padding(vertical = 4.dp),
                    )
                }
            }
        },
    )
}

/** 下载页分类位对非 E 站显示的短名。 */
private fun siteLabel(site: String): String = when (site) {
    SiteKey.PICACG -> "哔咔"
    SiteKey.HITOMI -> "hitomi"
    SiteKey.HTMANGA -> "绅士漫画"
    SiteKey.NHENTAI -> "nhentai"
    SiteKey.JM -> "禁漫"
    else -> site
}
