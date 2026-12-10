package com.hippo.ehviewer.ui.settings

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.launchIO
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.hippo.ehviewer.util.AppConfig
import com.hippo.ehviewer.util.AppLog
import com.hippo.ehviewer.util.FileUtils
import com.hippo.ehviewer.util.StorageEntry
import com.hippo.ehviewer.util.StorageKind
import com.hippo.ehviewer.util.StoragePaths
import com.hippo.ehviewer.util.StorageUsage
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import java.io.File
import splitties.init.appCtx

/**
 * 存储占用：分项显示 + 能清的给清。
 *
 * 数字口径和 `run-as du` 对齐（见 `StorageUsage` 的注释）：总量就是
 * `cacheDir + filesDir + databases + download` 四处的真实字节数，各项从总量里分，
 * 剩下的进「其他」，所以**各项之和一定等于顶部总数**。
 */
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.StorageScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var entries by remember { mutableStateOf<List<StorageEntry>?>(null) }
    var measuring by remember { mutableStateOf(false) }
    var confirmKind by remember { mutableStateOf<StorageKind?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        measuring = true
        runCatching { StorageUsage.measure(storagePaths()) }
            .onSuccess { entries = it }
            .onFailure { AppLog.w("STORAGE", "measure failed", it) }
        measuring = false
    }

    androidx.compose.runtime.LaunchedEffect(Unit) { refresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(id = R.string.settings_storage)) },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        val list = entries
        LazyColumn(
            modifier = Modifier.padding(padding).nestedScroll(scrollBehavior.nestedScrollConnection),
        ) {
            item {
                TotalCard(
                    total = list?.let(StorageUsage::total) ?: 0L,
                    files = list?.sumOf { it.files } ?: 0,
                    measuring = measuring,
                )
            }
            items(list.orEmpty(), key = { it.kind.name }) { entry ->
                StorageRow(
                    entry = entry,
                    onClean = { confirmKind = entry.kind },
                )
                HorizontalDivider()
            }
            item {
                Text(
                    text = stringResource(id = R.string.storage_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
                if (Settings.downloadScheme.value != null) {
                    Text(
                        text = stringResource(id = R.string.storage_saf_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }

    confirmKind?.let { kind ->
        val name = stringResource(kind.titleRes())
        AlertDialog(
            onDismissRequest = { confirmKind = null },
            title = { Text(text = stringResource(id = R.string.storage_confirm_title, name)) },
            text = { Text(text = stringResource(id = kind.confirmRes())) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmKind = null
                        launchIO {
                            val cleaned = StorageUsage.clean(kind, storagePaths())
                            launch { refresh() }
                            message = appCtx.getString(R.string.storage_clean_done, FileUtils.humanReadableByteCount(cleaned.bytes))
                        }
                    },
                ) { Text(text = stringResource(id = R.string.storage_clean)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmKind = null }) { Text(text = androidx.compose.ui.res.stringResource(android.R.string.cancel)) }
            },
        )
    }

    message?.let { text ->
        AlertDialog(
            onDismissRequest = { message = null },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } },
            text = { Text(text = text) },
        )
    }
}

@Composable
private fun TotalCard(total: Long, files: Int, measuring: Boolean) {
    Card(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = FileUtils.humanReadableByteCount(total),
                style = MaterialTheme.typography.headlineMedium,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(id = R.string.storage_total_summary, files),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (measuring) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(start = 12.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun StorageRow(entry: StorageEntry, onClean: () -> Unit) {
    ListItem(
        headlineContent = { Text(text = stringResource(id = entry.kind.titleRes())) },
        supportingContent = {
            Text(text = stringResource(id = entry.kind.summaryRes()))
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = FileUtils.humanReadableByteCount(entry.bytes),
                    style = MaterialTheme.typography.titleMedium,
                )
                // 不可清的（数据库、同步日志）不给按钮：按了也没用，不如明说为什么
                if (entry.kind.cleanable) {
                    TextButton(onClick = onClean) { Text(text = stringResource(id = R.string.storage_clean)) }
                }
            }
        },
    )
}

private fun StorageKind.titleRes() = when (this) {
    StorageKind.THUMBNAILS -> R.string.storage_thumbnails
    StorageKind.READER_IMAGE_CACHE -> R.string.storage_reader_cache
    StorageKind.DOWNLOAD_IMAGES -> R.string.storage_download_images
    StorageKind.DOWNLOAD_ARCHIVES -> R.string.storage_download_archives
    StorageKind.DATABASE -> R.string.storage_database
    StorageKind.SYNC_LOG -> R.string.storage_sync_log
    StorageKind.APP_LOG -> R.string.storage_app_log
    StorageKind.TEMP -> R.string.storage_temp
    StorageKind.OTHER -> R.string.storage_other
}

private fun StorageKind.summaryRes() = when (this) {
    StorageKind.THUMBNAILS -> R.string.storage_thumbnails_summary
    StorageKind.READER_IMAGE_CACHE -> R.string.storage_reader_cache_summary
    StorageKind.DOWNLOAD_IMAGES -> R.string.storage_download_images_summary
    StorageKind.DOWNLOAD_ARCHIVES -> R.string.storage_download_archives_summary
    StorageKind.DATABASE -> R.string.storage_database_summary
    StorageKind.SYNC_LOG -> R.string.storage_sync_log_summary
    StorageKind.APP_LOG -> R.string.storage_app_log_summary
    StorageKind.TEMP -> R.string.storage_temp_summary
    StorageKind.OTHER -> R.string.storage_other_summary
}

private fun StorageKind.confirmRes() = when (this) {
    StorageKind.DOWNLOAD_IMAGES, StorageKind.DOWNLOAD_ARCHIVES -> R.string.storage_confirm_download
    StorageKind.THUMBNAILS -> R.string.storage_confirm_thumbnails
    StorageKind.READER_IMAGE_CACHE -> R.string.storage_confirm_reader_cache
    StorageKind.APP_LOG -> R.string.storage_confirm_logs
    else -> R.string.storage_confirm_temp
}

/** 阅读器图片缓存：cache 下除缩略图、临时文件、更新包之外的目录，按源分（image_cache / hitomi / htmanga / picacg…）。 */
private fun readerImageCaches(): List<File> {
    val thumb = File(appCtx.cacheDir, "thumb").name
    return appCtx.cacheDir.listFiles()
        ?.filter { it.isDirectory && it.name != thumb && it.name !in setOf("temp", "update") }
        .orEmpty()
}

/** 各目录的真实位置。设备上只有这一处知道「东西到底在哪」，逻辑本身都在 [StorageUsage]。 */
private fun storagePaths(): StoragePaths {
    // 用户把下载目录放到 SAF 上时，这里读不到大小，界面上如实说明
    val onSaf = Settings.downloadScheme.value != null
    return StoragePaths(
        thumbCache = File(appCtx.cacheDir, "thumb"),
        readerImageCache = readerImageCaches(),
        download = if (onSaf) null else AppConfig.defaultDownloadDir,
        database = appCtx.getDatabasePath("eh.db"),
        syncLog = File(appCtx.filesDir, "sync"),
        appLog = AppLog.internalDir,
        crashLog = File(appCtx.filesDir, "crash"),
        cacheDir = appCtx.cacheDir,
        filesDir = appCtx.filesDir,
    )
}
