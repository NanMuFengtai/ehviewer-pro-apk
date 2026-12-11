package com.hippo.ehviewer.ui.settings

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import com.ehviewer.core.files.delete
import com.ehviewer.core.files.metadataOrNull
import com.ehviewer.core.files.sendTo
import com.ehviewer.core.files.toOkioPath
import com.ehviewer.core.i18n.R
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.BuildConfig
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.data.FavListUrlBuilder
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.config.ConfigExport
import com.hippo.ehviewer.database.ImportCandidateVerdict
import com.hippo.ehviewer.database.databaseExportFileName
import com.hippo.ehviewer.database.evaluateImportCandidate
import com.hippo.ehviewer.download.downloadLocation
import com.hippo.ehviewer.ktor.isCronetAvailable
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.hippo.ehviewer.ui.showRestartDialog
import com.hippo.ehviewer.util.AdsPlaceholderFile
import com.hippo.ehviewer.util.AppConfig
import com.hippo.ehviewer.util.CrashHandler
import com.hippo.ehviewer.util.ReadableTime
import com.hippo.ehviewer.util.displayPath
import com.hippo.ehviewer.util.getAppLanguage
import com.hippo.ehviewer.util.getLanguageDisplayName
import com.hippo.ehviewer.util.getLanguages
import com.hippo.ehviewer.util.setAppLanguage
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import java.io.File
import java.time.LocalDateTime
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.merge
import me.zhanghai.compose.preference.DropdownListPreference
import moe.tarsin.coroutines.runSuspendCatching
import moe.tarsin.snackbar
import moe.tarsin.string

context(ctx: Context)
private fun dumplog(uri: Uri): Unit = with(ctx) {
    grantUriPermission(BuildConfig.APPLICATION_ID, uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    contentResolver.openOutputStream(uri)?.use { outputStream ->
        val files = ArrayList<File>()
        AppConfig.externalParseErrorDir?.listFiles()?.let { files.addAll(it) }
        AppConfig.externalCrashDir?.listFiles()?.let { files.addAll(it) }
        ZipOutputStream(outputStream).use { zipOs ->
            files.forEach { file ->
                if (!file.isFile) return@forEach
                val entry = ZipEntry(file.name)
                zipOs.putNextEntry(entry)
                file.inputStream().use { it.copyTo(zipOs) }
            }
            val logcatEntry = ZipEntry("logcat-" + ReadableTime.getFilenamableTime() + ".txt")
            zipOs.putNextEntry(logcatEntry)
            CrashHandler.collectInfo(zipOs.writer())
            Runtime.getRuntime().exec("logcat -d").inputStream.use { it.copyTo(zipOs) }
        }
    }
}

context(ctx: Context)
private suspend fun exportDatabase(uri: Uri): Int {
    ctx.grantUriPermission(BuildConfig.APPLICATION_ID, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return EhDB.exportDB(uri.toOkioPath())
}

context(ctx: Context)
private suspend fun importDatabase(uri: Uri): EhDB.ImportResult {
    ctx.grantUriPermission(BuildConfig.APPLICATION_ID, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return EhDB.importDB(uri.toOkioPath())
}

/** 刚导出完的那份备份：给页面上「已导出 …（1.2 MB）」和「打开下载目录」用。 */
private data class ExportInfo(val path: String, val bytes: Long, val version: Int) {
    val sizeLabel: String
        get() = when {
            bytes >= 1 shl 20 -> "%.1f MB".format(bytes / 1048576.0)
            bytes >= 1 shl 10 -> "%.0f KB".format(bytes / 1024.0)
            else -> "$bytes B"
        }
}

/** 选完文件、还没确认的那一份。确认框关掉就丢掉。 */
private data class PendingImport(val uri: Uri, val verdict: ImportCandidateVerdict)

/** 拉起系统文件管理器停在 Download 目录。各家实现不一样，打不开由调用方提示路径。 */
private fun openDownloadFolder(ctx: Context) {
    val uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download")
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "resource/folder")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    ctx.startActivity(intent)
}

@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.AdvancedScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val ctx = LocalContext.current
    fun launchSnackbar(message: String) = launch { snackbar(message) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(id = R.string.settings_advanced)) },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { paddingValues ->
        Column(modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection).verticalScroll(rememberScrollState()).padding(paddingValues)) {
            SwitchPreference(
                title = stringResource(id = R.string.settings_advanced_save_parse_error_body),
                summary = stringResource(id = R.string.settings_advanced_save_parse_error_body_summary),
                state = Settings.saveParseErrorBody.asMutableState(),
            )
            val stripAds = Settings.stripExtraneousAds.asMutableState()
            SwitchPreference(
                title = stringResource(id = R.string.settings_block_extraneous_ads),
                state = stripAds,
            )
            AnimatedVisibility(visible = stripAds.value) {
                LauncherPreference(
                    title = stringResource(id = R.string.settings_ads_placeholder),
                    contract = ActivityResultContracts.PickVisualMedia(),
                    key = PickVisualMediaRequest(mediaType = ImageOnly),
                ) { uri ->
                    withIOContext {
                        if (uri != null) {
                            uri.toOkioPath() sendTo AdsPlaceholderFile
                        } else {
                            AdsPlaceholderFile.delete()
                        }
                    }
                }
            }
            SwitchPreference(
                title = stringResource(id = R.string.settings_advanced_save_crash_log),
                summary = stringResource(id = R.string.settings_advanced_save_crash_log_summary),
                state = Settings.saveCrashLog.asMutableState(),
            )
            val dumpLogError = stringResource(id = R.string.settings_advanced_dump_logcat_failed)
            LauncherPreference(
                title = stringResource(id = R.string.settings_advanced_dump_logcat),
                summary = stringResource(id = R.string.settings_advanced_dump_logcat_summary),
                contract = ActivityResultContracts.CreateDocument("application/zip"),
                key = "log-" + ReadableTime.getFilenamableTime() + ".zip",
            ) { uri ->
                uri?.run {
                    runCatching {
                        dumplog(uri)
                        launchSnackbar(string(R.string.settings_advanced_dump_logcat_to, uri.displayPath))
                    }.onFailure {
                        launchSnackbar(dumpLogError)
                        logcat(it)
                    }
                }
            }
            SimpleMenuPreferenceInt(
                title = stringResource(id = R.string.settings_advanced_read_cache_size),
                entry = com.hippo.ehviewer.R.array.read_cache_size_entries,
                entryValueRes = com.hippo.ehviewer.R.array.read_cache_size_entry_values,
                state = Settings.readCacheSize.asMutableState(),
            )
            var currentLanguage by remember { mutableStateOf(getAppLanguage()) }
            val languages = remember { getLanguages() }
            DropdownListPreference(
                value = currentLanguage,
                onValueChange = {
                    setAppLanguage(it)
                    currentLanguage = it
                },
                items = languages,
                title = { Text(stringResource(id = R.string.settings_advanced_app_language_title)) },
                summary = { Text(languages[currentLanguage] ?: getLanguageDisplayName(currentLanguage)) },
            )
            if (isCronetAvailable) {
                val enableCronet = Settings.enableCronet.asMutableState()
                if (BuildConfig.DEBUG || !enableCronet.value) {
                    SwitchPreference(
                        title = stringResource(R.string.settings_advanced_enable_cronet),
                        state = enableCronet,
                    )
                }
                AnimatedVisibility(enableCronet.value) {
                    SwitchPreference(
                        title = stringResource(id = R.string.settings_advanced_enable_quic),
                        state = Settings.enableQuic.asMutableState(),
                    )
                }
                LaunchedEffect(Unit) {
                    merge(
                        Settings.enableCronet.changesFlow(),
                        Settings.enableQuic.changesFlow(),
                    ).collectLatest {
                        showRestartDialog()
                    }
                }
            }
            IntSliderPreference(
                maxValue = 16384,
                step = 3,
                title = stringResource(id = R.string.settings_advanced_hardware_bitmap_threshold),
                summary = stringResource(id = R.string.settings_advanced_hardware_bitmap_threshold_summary),
                state = Settings.hardwareBitmapThreshold.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.preload_thumb_aggressively),
                state = Settings.preloadThumbAggressively.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.pref_reader_preview_first),
                summary = stringResource(id = R.string.pref_reader_preview_first_summary),
                state = Settings.readerPreviewFirst.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.animate_items),
                summary = stringResource(id = R.string.animate_items_summary),
                state = Settings.animateItems.asMutableState(),
            )
            SwitchPreference(
                title = stringResource(id = R.string.desktop_site),
                summary = stringResource(id = R.string.desktop_site_summary),
                state = Settings.desktopSite.asMutableState(),
            )
            // 主路径：直接写进下载目录。SAF 的「保存」入口在模拟器上点不出来，普通用户也常找不到，
            // 所以默认这条路不需要选位置，点一下就落盘，路径和大小写在下面。
            var exportInfo by remember { mutableStateOf<ExportInfo?>(null) }
            val exportFailed = stringResource(id = R.string.settings_advanced_export_data_failed)
            WorkPreference(
                title = "导出数据库到下载目录",
                summary = exportInfo?.let { "已导出 v${it.version}：${it.path}（${it.sizeLabel}）" }
                    ?: "直接写进下载目录，不需要选位置",
            ) {
                runCatching {
                    val target = downloadLocation / databaseExportFileName(LocalDateTime.now())
                    val version = EhDB.exportDB(target)
                    ExportInfo(path = target.toString(), bytes = target.metadataOrNull()?.size ?: 0L, version = version)
                }.onSuccess { info ->
                    exportInfo = info
                    launchSnackbar("已导出 v${info.version}：${info.path}（${info.sizeLabel}）")
                }.onFailure {
                    logcat(it)
                    launchSnackbar("$exportFailed：${it.message}")
                }
            }
            exportInfo?.let { info ->
                Preference(
                    title = "打开下载目录",
                    summary = info.path,
                    onClick = {
                        runCatching { openDownloadFolder(ctx) }
                            .onFailure { launchSnackbar("打不开文件管理器：${it.message}") }
                    },
                )
            }
            // 配置单独一份：只带设置项，能随手发出去、也能随手删，不掺收藏与历史。
            var configPath by remember { mutableStateOf<String?>(null) }
            WorkPreference(
                title = "导出配置到下载目录",
                summary = configPath ?: "只带设置：主题、站点、阅读器、下载、筛选，不含收藏与历史",
            ) {
                runCatching {
                    val target = downloadLocation / ConfigExport.suggestFileName()
                    val text = ConfigExport.exportJson()
                    okio.FileSystem.SYSTEM.write(target) { writeUtf8(text) }
                    target
                }.onSuccess { path ->
                    configPath = "已导出：$path"
                    launchSnackbar("已导出配置：$path")
                }.onFailure {
                    logcat(it)
                    launchSnackbar("导出配置失败：${it.message}")
                }
            }
            LauncherPreference(
                title = "导入配置…",
                summary = "只覆盖文件里带的设置项；收藏、历史、下载记录不受影响",
                contract = ActivityResultContracts.OpenDocument(),
                key = arrayOf("application/json"),
            ) { uri ->
                uri?.let {
                    runCatching {
                        val text = ctx.contentResolver.openInputStream(it)?.bufferedReader()?.use { r -> r.readText() }
                            ?: throw IllegalStateException("读不到这个文件")
                        ConfigExport.importJson(text)
                    }.onSuccess { count ->
                        launchSnackbar("已导入配置：$count 项设置（重启后全部生效）")
                    }.onFailure {
                        logcat(it)
                        launchSnackbar("导入配置失败：${it.message}")
                    }
                }
            }
            // 老路径留着：下载目录被改成 SAF 地址、或者想直接存到别处的人还要它。
            LauncherPreference(
                title = "导出到其他位置…",
                summary = "用系统选择器自己指定文件名",
                contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
                key = ReadableTime.getFilenamableTime() + ".db",
            ) { uri ->
                uri?.let {
                    runCatching { exportDatabase(uri) }.onSuccess { version ->
                        logcat("AdvancedScreen") { "exported schema v$version" }
                        launchSnackbar(string(R.string.settings_advanced_export_data_to, uri.displayPath))
                    }.onFailure {
                        logcat(it)
                        launchSnackbar(exportFailed)
                    }
                }
            }
            var pendingImport by remember { mutableStateOf<PendingImport?>(null) }
            val importFailed = stringResource(id = R.string.cant_read_the_file)
            val importSucceed = stringResource(id = R.string.settings_advanced_import_data_successfully)
            // 导入是整库替换、一点就覆盖，没有第二次机会。所以选完文件先只读地看一眼：
            // 哪个版本导出的、多少条记录，让用户确认了再动。
            LauncherPreference(
                title = stringResource(id = R.string.settings_advanced_import_data),
                summary = stringResource(id = R.string.settings_advanced_import_data_summary),
                contract = ActivityResultContracts.GetContent(),
                key = "application/octet-stream",
            ) { uri ->
                uri?.let {
                    launchSnackbar("正在读取备份信息…")
                    runCatching { EhDB.readImportCandidate(it.toOkioPath()) }
                        .onSuccess { info ->
                            pendingImport = PendingImport(
                                uri = it,
                                verdict = evaluateImportCandidate(info, EhDB.SCHEMA_VERSION),
                            )
                        }
                        .onFailure {
                            logcat(it)
                            launchSnackbar("$importFailed：${it.message}")
                        }
                }
            }
            pendingImport?.let { pending ->
                AlertDialog(
                    onDismissRequest = { pendingImport = null },
                    title = { Text(pending.verdict.title) },
                    text = { Text(pending.verdict.detail) },
                    confirmButton = {
                        if (pending.verdict.allowed) {
                            TextButton(onClick = {
                                pendingImport = null
                                launch {
                                    runCatching { importDatabase(pending.uri) }.onSuccess { result ->
                                        // 导入是整库替换，库已经关了：提示备份位置，然后重启进程，
                                        // 否则后面所有查询都会打到已关闭的库上。
                                        launchSnackbar(
                                            "$importSucceed（schema v${result.schemaVersion}，共 ${result.rows} 行）。" +
                                                "导入前的备份：${result.backupPath}，正在重启…",
                                        )
                                        delay(1_500)
                                        Process.killProcess(Process.myPid())
                                    }.onFailure {
                                        logcat(it)
                                        // 版本太新、数据不完整这些原因要直接说给用户听，不能只说「读不了」
                                        launchSnackbar("$importFailed：${it.message}")
                                    }
                                }
                            }) { Text("导入并重启") }
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingImport = null }) {
                            Text(if (pending.verdict.allowed) "取消" else "知道了")
                        }
                    },
                )
            }
            // 备份位置写在页面上：导入失败、或者后悔想换回旧库时，用户得知道去哪儿找。
            Preference(
                title = "导入前的备份位置",
                summary = "每次导入都会先把当前库备份到这里：" +
                    "应用私有目录 files/migration-backup/import-<时间戳>.db（重装 App 前请先导出一份到下载目录）",
            )
            // 迁移失败时把现场摆到用户面前：备份在私有目录里，SAF 选择器够不着，
            // 所以先提供一个「导出成单文件」的入口，导出后再用上面的「导入数据」导回来。
            EhDB.migrationFailure?.let { failure ->
                LauncherPreference(
                    title = "迁移失败：导出旧库备份",
                    summary = "原因：${failure.message}\n导出后可用上面的「导入数据」把它导回来（数据不受影响，只是这次没能自动升级）",
                    contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
                    key = "eh-recovered-${ReadableTime.getFilenamableTime()}.db",
                ) { uri ->
                    uri?.let {
                        runCatching {
                            val src = File(failure.backupDir, EhDB.RECOVERED_DB)
                            check(src.isFile) { "备份目录里没有可导出的单文件副本（原库可能坏到无法整理）" }
                            ctx.contentResolver.openOutputStream(it)?.use { out ->
                                src.inputStream().use { input -> input.copyTo(out) }
                            } ?: error("打不开导出目标")
                            launchSnackbar("已导出旧库备份：${it.displayPath}")
                        }.onFailure { e ->
                            logcat(e)
                            launchSnackbar("导出旧库失败：${e.message}")
                        }
                    }
                }
            }
            WebDavSyncSection()
            val hasSignedIn by Settings.hasSignedIn.collectAsState()
            if (hasSignedIn) {
                val backupNothing = stringResource(id = R.string.settings_advanced_backup_favorite_nothing)
                val backupFailed = stringResource(id = R.string.settings_advanced_backup_favorite_failed)
                val backupSucceed = stringResource(id = R.string.settings_advanced_backup_favorite_success)
                Preference(
                    title = stringResource(id = R.string.settings_advanced_backup_favorite),
                    summary = stringResource(id = R.string.settings_advanced_backup_favorite_summary),
                ) {
                    val favListUrlBuilder = FavListUrlBuilder()
                    var favTotal = 0
                    var favIndex = 0
                    tailrec suspend fun doBackup() {
                        val result = EhEngine.getFavorites(favListUrlBuilder.build())
                        if (result.galleryInfoList.isEmpty()) {
                            launchSnackbar(backupNothing)
                        } else {
                            if (favTotal == 0) favTotal = result.countArray.sum()
                            favIndex += result.galleryInfoList.size
                            val status = "($favIndex/$favTotal)"
                            EhDB.putLocalFavorites(result.galleryInfoList)
                            launchSnackbar(string(R.string.settings_advanced_backup_favorite_start, status))
                            if (result.next != null) {
                                delay(Settings.downloadDelay.value.toLong())
                                favListUrlBuilder.setIndex(result.next, true)
                                doBackup()
                            }
                        }
                    }
                    launch {
                        runSuspendCatching {
                            doBackup()
                        }.onSuccess {
                            launchSnackbar(backupSucceed)
                        }.onFailure {
                            logcat(it)
                            launchSnackbar(backupFailed)
                        }
                    }
                }
            }
            Preference(title = stringResource(id = R.string.open_by_default)) {
                openByDefaultSettings()
            }
        }
    }
}

context(ctx: Context)
private fun openByDefaultSettings() = with(ctx) {
    try {
        @SuppressLint("InlinedApi")
        val intent = Intent(
            ACTION_APP_OPEN_BY_DEFAULT_SETTINGS,
            "package:$packageName".toUri(),
        )
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        val intent = Intent(
            ACTION_APPLICATION_DETAILS_SETTINGS,
            "package:$packageName".toUri(),
        )
        startActivity(intent)
    }
}
