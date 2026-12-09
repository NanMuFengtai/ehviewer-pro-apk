package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.ehviewer.core.download.QueueItem
import com.ehviewer.core.download.QueueItemStatus
import com.hippo.ehviewer.ios.download.CbzExporter
import com.hippo.ehviewer.ios.download.CbzShare
import com.hippo.ehviewer.ios.download.DownloadState
import com.hippo.ehviewer.ios.download.DownloadStore
import com.hippo.ehviewer.ios.download.IosDownloadQueue
import com.hippo.ehviewer.ios.download.IosDownloader
import com.hippo.ehviewer.ios.net.IosLog
import com.hippo.ehviewer.ios.source.Site
import com.hippo.ehviewer.ios.source.coreSourceId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 下载页（iOS 版）。
 *
 * 五站共用、**按当前站点隔离**（和抽屉里的站点胶囊一致）：切换站点后只看到那个站的下载。
 * 和 Android 的下载页差得多的地方：
 * - E 站的下载 iOS 还不支持，所以这里通常只有 hitomi / 绅士漫画 / 哔咔的条目；
 * - 没有通知/前台服务，所以显式写「离开 App 会暂停」。
 *
 * **多选**（2026-12-08 补，对齐 Android 那套）：
 * - 长按卡片进选择态；选择态里点卡片是切换选中，不再进详情；
 * - 顶栏变「已选 N」+「全选（只选当前可见）」/「退出」/「导出」；
 * - FAB 在选择态下变成批量菜单：开始 / 暂停 / 删除 / 导出 CBZ；
 * - 条目消失（删掉、切站点）时只保留可见项的选中，退出选择态清空。
 *
 * Android 那边踩过的坑这里提前规避：卡片**整块**接 `combinedClickable`，
 * 不再让内层任何可点区域去吃掉长按（Android 的封面内层 Card 吃过一次，见 `MULTI-SOURCE-DOWNLOAD.md` §14）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    site: Site,
    onBack: () -> Unit,
    onOpen: (Site, Long, String, String) -> Unit,
    /**
     * 冒烟专用：自动跑一遍选择态脚本（正式包恒 false）。
     *
     * 长按 → 点第二张 → 全选 → 退出，四步之间各停 2.5 秒给截图留窗口；
     * 走的是和真实手势**同一批函数**（enterSelection / toggleSelection / selectAllVisible / exitSelection），
     * 不绕过 UI 逻辑。
     */
    smokeSelect: Boolean = false,
    /** 冒烟专用：跑完选择脚本后，再执行一次批量动作（`"delete"` / `"export"`，正式包恒 null）。 */
    smokeBatch: String? = null,
    modifier: Modifier = Modifier,
) {
    var tick by remember { mutableIntStateOf(0) }
    // 每秒刷新一次列表里的状态/进度（条目不多，轮询足够）
    LaunchedEffect(site) {
        while (true) {
            tick++
            delay(1_000)
        }
    }
    // 打开页面先校正一次：显示「下载中」但引擎没在跑（被系统挂起/杀过）→ 改「已暂停」
    LaunchedEffect(Unit) {
        DownloadStore.repairCompleted()
        DownloadStore.reconcileRunning(IosDownloader.isRunning())
    }
    val entries = remember(tick, site) { DownloadStore.all(site) }
    val scope = rememberCoroutineScope()
    // 每本的导出结果文案（key = site:gid）：成功了显示「已导出 N 页 / X MB」
    var exportNotes by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var exporting by remember { mutableStateOf<String?>(null) }

    // ---------- 多选 ----------
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var batchOpen by remember { mutableStateOf(false) }
    var batchNote by remember { mutableStateOf<String?>(null) }
    var batchBusy by remember { mutableStateOf(false) }

    fun keyOf(entry: DownloadStore.Entry) = "${entry.site.name}:${entry.galleryId}"
    val visibleKeys = entries.map { keyOf(it) }.toSet()

    /** 选择态日志：判据就是这几行（`[select]`），和 Android 的 `DownloadSelection` 同口径。 */
    fun logSelect(event: String, before: Int) {
        IosLog.append("[select] $event count=$before->${selected.size} active=$selecting site=${site.name}")
    }

    fun enterSelection(entry: DownloadStore.Entry, how: String) {
        val before = selected.size
        selecting = true
        batchOpen = false
        selected = selected + keyOf(entry)
        logSelect("select gid=${entry.galleryId} how=$how", before)
    }

    fun toggleSelection(entry: DownloadStore.Entry, how: String) {
        val key = keyOf(entry)
        val before = selected.size
        selected = if (key in selected) selected - key else selected + key
        selecting = selected.isNotEmpty()
        if (!selecting) batchOpen = false
        logSelect("toggle gid=${entry.galleryId} how=$how", before)
    }

    fun exitSelection(reason: String) {
        val before = selected.size
        selected = emptySet()
        selecting = false
        batchOpen = false
        logSelect("exit reason=$reason", before)
    }

    fun selectAllVisible() {
        val before = selected.size
        selected = visibleKeys
        selecting = selected.isNotEmpty()
        logSelect("selectAll visible=${visibleKeys.size}", before)
    }

    /** 选中项里"还在列表上"的那些（删掉/换站点后不能拿旧 key 去操作）。 */
    fun selectedEntries(): List<DownloadStore.Entry> = entries.filter { keyOf(it) in selected }

    fun batchDelete() {
        val targets = selectedEntries()
        if (targets.isEmpty()) {
            batchNote = "没有选中的条目"
            return
        }
        IosDownloader.pause()
        var removed = 0
        for (entry in targets) {
            runCatching { DownloadStore.remove(entry.site, entry.galleryId) }.onSuccess { removed++ }
        }
        IosLog.append("[select] batch delete removed=$removed targets=${targets.size}")
        batchNote = "已删除 $removed 本"
        exitSelection("batchDelete")
        tick++
    }

    fun batchExport() {
        val targets = selectedEntries().filter { it.state == DownloadState.FINISHED }
        if (targets.isEmpty()) {
            batchNote = "选中的里没有已下完的"
            IosLog.append("[select] batch export skip: 没有已下完的 selected=${selected.size}")
            return
        }
        batchBusy = true
        scope.launch {
            var ok = 0
            var pages = 0
            var bytes = 0L
            var firstPath: String? = null
            for ((index, entry) in targets.withIndex()) {
                batchNote = "导出 ${index + 1}/${targets.size}…"
                runCatching {
                    CbzExporter.export(entry.site, entry.galleryId, entry.site.coreSourceId)
                }.onSuccess { result ->
                    ok++
                    pages += result.totalPages
                    bytes += result.totalBytes
                    if (firstPath == null) firstPath = result.files.firstOrNull()?.path
                }.onFailure { error ->
                    IosLog.append("[select] export failed ${entry.galleryId}: ${error.message}")
                }
            }
            batchNote = "已导出 $ok/${targets.size} 本 · $pages 页 · ${formatBytes(bytes)}"
            IosLog.append("[select] batch export ok=$ok targets=${targets.size} pages=$pages bytes=$bytes")
            batchBusy = false
            tick++
            // 多本时只弹第一个包（iOS 分享面板一次一个文件），其余已在下载目录里
            firstPath?.let { CbzShare.present(it) }
        }
    }

    /**
     * 批量开始：**入队**，不在这里循环下载。
     *
     * 队列本身（排队/当前第几本/暂停/取消/失败重试）在 `IosDownloadQueue` + core 的
     * `DownloadQueues` 里；这里只负责把选中的条目变成 [QueueItem] 塞进去。
     */
    fun batchStart() {
        val targets = selectedEntries().filter { it.state != DownloadState.FINISHED }
        if (targets.isEmpty()) {
            batchNote = "选中的都已下完"
            return
        }
        val items = targets.map {
            QueueItem(site = it.site.name, galleryId = it.galleryId, title = it.title)
        }
        IosDownloadQueue.enqueue(items)
        IosLog.append("[select] batch queue targets=${items.size} selected=${selected.size}")
        batchNote = "已加入队列 ${items.size} 本"
        exitSelection("batchQueue")
        tick++
    }

    // 条目消失（被删、切站点）：只保留仍然可见的选中项
    LaunchedEffect(visibleKeys) {
        if (selected.isNotEmpty() && !visibleKeys.containsAll(selected)) {
            val before = selected.size
            selected = selected.intersect(visibleKeys)
            selecting = selected.isNotEmpty()
            if (!selecting) batchOpen = false
            logSelect("retain visible=${visibleKeys.size}", before)
        }
    }

    // 冒烟：长按 → 点第二张 → 全选 → 退出（每步 2.5 秒，给截图留窗口）
    LaunchedEffect(smokeSelect) {
        if (!smokeSelect) return@LaunchedEffect
        delay(2_000)
        val list = DownloadStore.all(site)
        if (list.isEmpty()) {
            IosLog.append("[select] smoke: 列表为空")
            return@LaunchedEffect
        }
        enterSelection(list[0], how = "longPress")
        delay(2_500)
        if (list.size > 1) toggleSelection(list[1], how = "tap")
        delay(2_500)
        selectAllVisible()
        delay(2_500)
        when (smokeBatch) {
            "delete" -> {
                // 只删假条目，别把真实夹具删掉（删之前把 key 记进日志，出问题能对上）
                IosLog.append("[select] smoke batch=delete selected=${selected.sorted()}")
                batchDelete()
            }

            "export" -> {
                IosLog.append("[select] smoke batch=export selected=${selected.sorted()}")
                batchExport()
            }

            else -> exitSelection("smoke")
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(if (selecting) "已选 ${selected.size}" else "下载（${entries.size}）")
                },
                navigationIcon = {
                    TextButton(onClick = { if (selecting) exitSelection("topBarExit") else onBack() }) {
                        Text(if (selecting) "退出" else "返回")
                    }
                },
                actions = {
                    if (selecting) {
                        TextButton(onClick = { selectAllVisible() }) { Text("全选") }
                        TextButton(
                            enabled = selected.isNotEmpty() && !batchBusy,
                            onClick = { batchExport() },
                        ) { Text(if (batchBusy) "导出中…" else "导出") }
                    }
                },
            )
        },
        floatingActionButton = {
            if (selecting) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (batchOpen) {
                        ElevatedCard(shape = RoundedCornerShape(12.dp)) {
                            Column(modifier = Modifier.padding(6.dp)) {
                                TextButton(
                                    enabled = !batchBusy,
                                    onClick = { batchOpen = false; batchStart() },
                                ) { Text("开始") }
                                TextButton(
                                    enabled = !batchBusy,
                                    onClick = {
                                        batchOpen = false
                                        IosDownloader.pause()
                                        IosLog.append("[select] batch pause selected=${selected.size}")
                                        batchNote = "已暂停"
                                    },
                                ) { Text("暂停") }
                                TextButton(
                                    enabled = !batchBusy,
                                    onClick = { batchOpen = false; batchDelete() },
                                ) { Text("删除") }
                                TextButton(
                                    enabled = !batchBusy,
                                    onClick = { batchOpen = false; batchExport() },
                                ) { Text("导出 CBZ") }
                            }
                        }
                    }
                    FloatingActionButton(
                        onClick = {
                            batchOpen = !batchOpen
                            IosLog.append("[select] fab open=$batchOpen count=${selected.size}")
                        },
                    ) { Text(if (batchOpen) "✕" else "批量") }
                }
            }
        },
    ) { padding ->
        if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("这个站点还没有下载", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "在详情页点「下载」就会出现在这里。iOS 只在前台下载，离开 App 会暂停、回来自动继续。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
            ) {
                batchNote?.let { note ->
                    item {
                        Text(
                            note,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }
                // 队列横幅：从任何页面回来都看得到同一份进度（状态是单例）
                item { DownloadQueueBanner() }
                items(entries, key = { "${it.site.name}-${it.galleryId}" }) { entry ->
                    val ui = rememberDownloadUiState(entry.site, entry.galleryId)
                    // 完成态文案对齐 Android：「2 話 · 24P」；页数取磁盘实际（删过话就变小）。
                    // 只在完成态算，避免下载中每 500ms 扫一次目录。
                    val chapterPages = if (ui.state == DownloadState.FINISHED) {
                        remember(ui.done, ui.total) {
                            DownloadStore.chapterPageCounts(entry.site, entry.galleryId)
                        }
                    } else {
                        emptyMap()
                    }
                    val isSelected = keyOf(entry) in selected
                    // 队列里的状态（失败要标红，让用户知道是哪本挂了）
                    val queueItem = IosDownloadQueue.state.value.items.firstOrNull { it.key == keyOf(entry) }
                    ElevatedCard(
                        shape = RoundedCornerShape(12.dp),
                        // 整块接手势：长按进选择态、选择态里点是切换选中。
                        // Android 那次「内层封面 Card 吃掉长按」就是因为把这两件事拆在了两层可点区域上。
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    if (selecting) {
                                        toggleSelection(entry, how = "tap")
                                    } else {
                                        onOpen(
                                            entry.site,
                                            entry.galleryId.toLongOrNull() ?: 0L,
                                            entry.galleryId,
                                            entry.title,
                                        )
                                    }
                                },
                                onLongClick = {
                                    if (selecting) {
                                        toggleSelection(entry, how = "longPress")
                                    } else {
                                        enterSelection(entry, how = "longPress")
                                    }
                                },
                            ),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (selecting) SelectionMark(isSelected)
                                Text(
                                    entry.title.ifBlank { "#${entry.galleryId}" },
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 2,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = when {
                                        ui.state == DownloadState.FINISHED && chapterPages.isNotEmpty() -> {
                                            // 有 chapterId 的清单就算「话」（单话本也显示 `1 話 · 12P`），
                                            // 没有 chapterId 的单话源（hitomi/绅漫）才只显示页数
                                            "${chapterPages.size} 話 · ${chapterPages.values.sum()}P"
                                        }

                                        ui.total > 0 -> "${ui.state.label} ${ui.done}/${ui.total}"
                                        else -> ui.state.label
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    "${ui.fraction.asPercent()}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            DownloadProgressBar(ui.fraction)
                            // 选择态里不显示每张卡的单本按钮，免得和批量动作混在一起
                            if (!selecting) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    val sourceId = entry.site.coreSourceId
                                    when (ui.state) {
                                        DownloadState.NONE, DownloadState.ERROR -> if (sourceId != null) {
                                            Button(
                                                onClick = {
                                                    IosDownloader.start(entry.site, sourceId, entry.galleryId)
                                                },
                                            ) { Text(if (ui.state == DownloadState.ERROR) "重试" else "下载") }
                                        }

                                        DownloadState.WAIT, DownloadState.DOWNLOADING -> OutlinedButton(
                                            onClick = { IosDownloader.pause() },
                                        ) { Text("暂停") }

                                        DownloadState.PAUSED -> if (sourceId != null) {
                                            Button(
                                                onClick = {
                                                    IosDownloader.resume(entry.site, sourceId, entry.galleryId)
                                                },
                                            ) { Text("继续") }
                                        }

                                        DownloadState.FINISHED -> Unit
                                    }
                                    if (ui.state == DownloadState.FINISHED) {
                                        val key = "${entry.site.name}:${entry.galleryId}"
                                        val busy = exporting == key
                                        TextButton(
                                            enabled = !busy,
                                            onClick = {
                                                exporting = key
                                                scope.launch {
                                                    runCatching {
                                                        CbzExporter.export(
                                                            site = entry.site,
                                                            galleryId = entry.galleryId,
                                                            sourceId = entry.site.coreSourceId,
                                                        )
                                                    }.onSuccess { result ->
                                                        val note = "已导出 ${result.totalPages} 页 / " +
                                                            formatBytes(result.totalBytes)
                                                        exportNotes = exportNotes + (key to note)
                                                        // 导出完直接弹系统分享，省一步（文件在下载目录里，不挪去 Caches）
                                                        result.files.firstOrNull()?.path?.let { CbzShare.present(it) }
                                                    }.onFailure { error ->
                                                        exportNotes = exportNotes + (
                                                            key to "导出失败：${error.message ?: error::class.simpleName}"
                                                            )
                                                    }
                                                    exporting = null
                                                    tick++
                                                }
                                            },
                                        ) { Text(if (busy) "导出中…" else "导出 CBZ") }
                                    }
                                    TextButton(
                                        onClick = {
                                            IosDownloader.pause()
                                            DownloadStore.remove(entry.site, entry.galleryId)
                                            tick++
                                        },
                                    ) { Text("删除") }
                                }
                            }
                            if (queueItem?.status == QueueItemStatus.FAILED) {
                                Text(
                                    "队列：失败（可点顶部「重试失败」重排）",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFD06060),
                                )
                            }
                            exportNotes["${entry.site.name}:${entry.galleryId}"]?.let { note ->
                                Text(
                                    note,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                item {
                    Text(
                        "离开 App 会暂停，回来自动继续。iOS 没有后台下载（系统限制），这是当前能做到的。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

/** 选择态的勾选标记：空心圆 / 实心圆 + ✓。 */
@Composable
private fun SelectionMark(selected: Boolean) {
    val primary = MaterialTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(if (selected) primary else Color.Transparent)
            .border(2.dp, primary, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Text(
                "✓",
                color = MaterialTheme.colorScheme.onPrimary,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

private fun Float.asPercent(): String = "${(this * 100).toInt()}%"

/** 人类可读的文件大小。 */
private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_048_576L -> "${bytes / 1_048_576L} MB"
    bytes >= 1024L -> "${bytes / 1024L} KB"
    else -> "$bytes B"
}
