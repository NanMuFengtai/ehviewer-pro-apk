package com.hippo.ehviewer.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.ehviewer.core.sync.SyncConflict
import com.ehviewer.core.sync.SyncDeviceInfo
import com.ehviewer.core.sync.SyncDeviceList
import com.ehviewer.core.sync.SyncDeviceState
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState
import com.hippo.ehviewer.sync.AutoSyncMode
import com.hippo.ehviewer.sync.AutoSyncScheduler
import com.hippo.ehviewer.sync.SyncClientFactory
import com.hippo.ehviewer.sync.SyncConflictAction
import com.hippo.ehviewer.sync.SyncDevices
import com.hippo.ehviewer.sync.SyncSecretStore
import com.hippo.ehviewer.sync.SyncTestConnection
import com.hippo.ehviewer.sync.SyncWorker
import com.hippo.ehviewer.sync.autoSyncSummary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import me.zhanghai.compose.preference.DropdownListPreference
import me.zhanghai.compose.preference.SwitchPreference

/**
 * WebDAV 同步设置（M4：测试连接、上次结果、冲突处理）。
 *
 * 进度条和失败原因都放这一屏：出错时用户不用去翻日志，知道是密码错了还是目录不能写。
 */
@Composable
fun WebDavSyncSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var hasPassword by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var lastResult by remember { mutableStateOf("") }
    var lastSyncAt by remember { mutableStateOf(0L) }
    var deviceId by remember { mutableStateOf("") }
    var conflicts by remember { mutableStateOf<List<SyncConflict>>(emptyList()) }
    var showWizard by remember { mutableStateOf(false) }

    /** 正在处理的那条冲突（`实体|主键`）；非空时整列不可点，也用来显示「正在处理…」 */
    var handlingSlot by remember { mutableStateOf<String?>(null) }

    /** 远端设备清单。null 表示还没读；空列表是合法的「只有本机/一台都没有」。 */
    var devices by remember { mutableStateOf<List<SyncDeviceInfo>>(emptyList()) }
    var devicesLoading by remember { mutableStateOf(false) }
    var devicesError by remember { mutableStateOf<String?>(null) }

    /** 点了「清理」但还没确认的那台 */
    var pendingRemoval by remember { mutableStateOf<SyncDeviceInfo?>(null) }

    val json = remember { Json { ignoreUnknownKeys = true } }

    fun reloadSummary() {
        lastResult = Settings.webDavLastResult.value.orEmpty()
        lastSyncAt = Settings.webDavLastSyncAt.value
        deviceId = Settings.webDavDeviceId.value.orEmpty()
        val raw = Settings.webDavConflicts.value
        conflicts = if (raw.isNullOrBlank()) {
            emptyList()
        } else {
            runCatching { json.decodeFromString<List<SyncConflict>>(raw) }.getOrDefault(emptyList())
        }
    }

    /**
     * 读远端设备清单。
     *
     * 失败要显式摆在界面上（码匠要求「离线时该块显式失败，不要静止不动」）：
     * 留一个空列表 + 一行错误，用户知道是没连上，而不是「远端真的只有我一台」。
     */
    fun refreshDevices() {
        if (devicesLoading) return
        devicesLoading = true
        devicesError = null
        scope.launch {
            val self = deviceId.ifEmpty { SyncClientFactory.deviceIdOf() }
            runCatching { SyncDevices.load(self) }
                .onSuccess { devices = SyncDeviceList.sortForDisplay(it, System.currentTimeMillis()) }
                .onFailure { devicesError = it.message ?: it::class.simpleName }
            devicesLoading = false
        }
    }

    LaunchedEffect(Unit) {
        val snapshot = Settings.snapshot()
        url = snapshot[Settings.webDavUrl]
        user = snapshot[Settings.webDavUser]
        hasPassword = SyncSecretStore.hasPassword()
        reloadSummary()
        // 有地址就顺手读一次设备列表：用户一进设置页就该看到「远端有谁」，
        // 而不是先点一下才知道。失败只标在这一块里，不弹 Toast 打扰。
        if (url.isNotEmpty()) refreshDevices()
    }

    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    // 同步跑在 WorkManager 里，页面退出也不会断；这里只负责把状态显示出来
    LaunchedEffect(Unit) {
        SyncWorker.observe(context).collect { infos ->
            val info = infos.lastOrNull() ?: return@collect
            busy = !info.state.isFinished
            when (info.state) {
                androidx.work.WorkInfo.State.ENQUEUED -> status = "等待网络…"
                androidx.work.WorkInfo.State.RUNNING -> status = "正在同步…"
                androidx.work.WorkInfo.State.SUCCEEDED -> {
                    status = "同步完成"
                    reloadSummary()
                }
                androidx.work.WorkInfo.State.FAILED -> status = "同步失败：检查地址、账号和目录权限"
                androidx.work.WorkInfo.State.BLOCKED -> status = "等待前一个任务…"
                else -> Unit
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        com.hippo.ehviewer.ui.settings.Preference(
            title = "WebDAV 同步",
            summary = "手动同步：收藏、画廊、阅读进度、历史（最近 ${Settings.webDavHistoryLimit.value} 条）",
        )
        // 第一次配置的人不知道「根目录」「历史上限」该怎么填，也不知道地址该填网页还是端点。
        // 向导只问必填的三样，跑完一次同步把 deviceId / maxSeq / 上次同步时间都初始化掉。
        Preference(
            title = "设置同步向导",
            summary = "三步走完就能用：填地址 → 测试连接 → 首次同步",
        ) { showWizard = true }
        if (showWizard) {
            SyncWizardDialog(
                onDismiss = {
                    showWizard = false
                    reloadSummary()
                },
            )
        }

        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            singleLine = true,
            label = { Text("服务器地址（如 https://dav.example.com/remote.php/dav/files/用户）") },
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        )
        OutlinedTextField(
            value = user,
            onValueChange = { user = it },
            singleLine = true,
            label = { Text("用户名") },
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            singleLine = true,
            label = { Text(if (hasPassword) "密码（已保存，留空表示不改）" else "密码") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        )

        Preference(
            title = "保存连接设置",
            summary = "密码只加密存在系统密钥库里，不进数据库也不进日志",
        ) {
            scope.launch {
                Settings.withMutableSnapshot {
                    it[Settings.webDavUrl] = url.trim()
                    it[Settings.webDavUser] = user.trim()
                }
                if (password.isNotEmpty()) {
                    SyncSecretStore.save(password)
                    password = ""
                    hasPassword = SyncSecretStore.hasPassword()
                }
                toast("已保存")
            }
        }

        Preference(
            title = if (testing) "正在测试连接…" else "测试连接",
            summary = "先确认地址、账号和根目录权限，再同步；不会改动任何数据",
        ) {
            if (testing) return@Preference
            testing = true
            scope.launch {
                val result = SyncTestConnection.run()
                testing = false
                status = if (result.ok) {
                    buildString {
                        append(result.message)
                        if (result.serverKind.isNotEmpty()) append("（${result.serverKind}）")
                        if (result.latencyMs > 0) append("，${result.latencyMs} ms")
                    }
                } else {
                    result.message
                }
                toast(status)
            }
        }

        Preference(
            title = if (busy) "正在同步…" else "立即同步",
            summary = status.ifEmpty { "点一下就把本机日志推上去、再把所有设备的合并下来" },
        ) {
            if (busy) return@Preference
            busy = true
            status = "已排队"
            SyncWorker.enqueue(context)
            toast("已开始同步，切走也不会中断")
        }

        // ---- 自动同步 ----
        // 默认关：自动联网这事不该替用户默认打开。
        var autoSyncMode by remember { mutableStateOf(AutoSyncMode.fromPref(Settings.webDavAutoSync.value)) }
        var autoSyncWifiOnly by remember { mutableStateOf(Settings.webDavAutoSyncWifiOnly.value) }
        var lastAutoSyncAt by remember { mutableStateOf(Settings.webDavLastAutoSyncAt.value) }
        DropdownListPreference(
            value = autoSyncMode,
            onValueChange = { mode ->
                autoSyncMode = mode
                Settings.webDavAutoSync.value = mode.pref
                AutoSyncScheduler.apply(context, mode, Settings.webDavAutoSyncWifiOnly.value)
                toast(
                    if (mode == AutoSyncMode.OFF) {
                        "已关闭自动同步，仍可随时点「立即同步」"
                    } else {
                        "自动同步：${mode.label}"
                    },
                )
            },
            items = AutoSyncMode.entries.associateWith { it.label },
            title = { Text("自动同步") },
            summary = { Text(autoSyncSummary(autoSyncMode, autoSyncWifiOnly, lastAutoSyncAt)) },
        )
        if (autoSyncMode != AutoSyncMode.OFF) {
            SwitchPreference(
                title = "自动同步仅在 Wi-Fi",
                summary = "打开后只有非计费网络才自动同步；手动同步不受影响",
                state = Settings.webDavAutoSyncWifiOnly.asMutableState(),
            )
            // 勾选框改的是 Settings，调度得跟着重排一次（约束变了）
            LaunchedEffect(autoSyncMode) {
                // changesFlow() 只发 Unit（「有变化」），值要自己重新读
                Settings.webDavAutoSyncWifiOnly.changesFlow().collect {
                    val wifiOnly = Settings.webDavAutoSyncWifiOnly.value
                    autoSyncWifiOnly = wifiOnly
                    AutoSyncScheduler.apply(context, autoSyncMode, wifiOnly)
                }
            }
        }
        LaunchedEffect(Unit) {
            Settings.webDavLastAutoSyncAt.changesFlow().collect {
                lastAutoSyncAt = Settings.webDavLastAutoSyncAt.value
            }
        }

        // ---- 上次同步 ----
        Preference(
            title = "上次同步",
            summary = buildString {
                append(
                    if (lastSyncAt == 0L) {
                        "还没同步过"
                    } else {
                        formatTimestamp(lastSyncAt)
                    },
                )
                if (lastResult.isNotEmpty()) append("\n").append(lastResult)
                if (deviceId.isNotEmpty()) append("\n本设备 ID：").append(deviceId.take(8))
            },
        )

        // ---- 冲突 ----
        if (conflicts.isNotEmpty()) {
            Preference(
                title = "冲突待处理（${conflicts.size}）",
                summary = if (handlingSlot != null) {
                    "正在处理一条冲突，写完本机日志就好，下次同步上传。处理期间先别点别的。"
                } else {
                    "同一本在两个设备上都被修改过，合并时保留了较新的那条。可以逐个选择保留哪边。"
                },
            )
            conflicts.forEachIndexed { index, conflict ->
                val slot = "${conflict.entity}|${conflict.key}"
                val working = handlingSlot == slot
                Preference(
                    title = if (working) "$slot · 正在处理…" else conflictTitle(conflict),
                    summary = if (working) {
                        "正在把选择写进本机日志"
                    } else {
                        "合并时保留了「${conflict.winner.dev}」的版本；「${conflict.loser.dev}」的修改被盖掉"
                    },
                ) {
                    // 处理期间整列都不可点：连点两条会让第一条的收口 seq 被第二条覆盖
                    if (handlingSlot != null) return@Preference
                    handlingSlot = slot
                    scope.launch {
                        val localWins = SyncConflictAction.isLocalSide(conflict)
                        val startedAt = System.currentTimeMillis()
                        val failure = runCatching {
                            // 处理 + 记收口 seq 绑在一起：本地赢时收口 seq 是新推 op 的 seq
                            SyncConflictAction.apply(conflict, localWins)
                        }.exceptionOrNull()
                        // 处理本身只是本地写（几十毫秒），留个最短展示时间，免得闪一下什么都看不见
                        val elapsed = System.currentTimeMillis() - startedAt
                        if (elapsed < MIN_HANDLING_MILLIS) delay(MIN_HANDLING_MILLIS - elapsed)
                        handlingSlot = null
                        if (failure != null) {
                            toast("处理失败：${failure.message ?: failure::class.simpleName}")
                            return@launch
                        }
                        toast(if (localWins) "已把本地版本标记为最新，下次同步推送" else "已恢复远端版本")
                        // A+C：只移除被处理的这一条。
                        // 存储必须跟着改：`reloadSummary()` 是重新读 `webdav_conflicts` 的，
                        // 不清存储的话这一条会立刻被读回来。质检那台「处理完照样显示 1 个冲突」
                        // 就是这个——Toast 都弹了，行还在。
                        val remaining = conflicts.filterNot {
                            it.entity == conflict.entity && it.key == conflict.key &&
                                it.winner.seq == conflict.winner.seq
                        }
                        conflicts = remaining
                        val newSummary = updateConflictCount(lastResult, remaining.size)
                        lastResult = newSummary
                        Settings.withMutableSnapshot {
                            it[Settings.webDavConflicts] = if (remaining.isEmpty()) {
                                null
                            } else {
                                json.encodeToString(remaining)
                            }
                            it[Settings.webDavLastResult] = newSummary
                        }
                    }
                }
            }
        }

        // ---- 已连接的设备 ----
        Preference(
            title = if (devicesLoading) {
                "已连接的设备 · 正在读取…"
            } else if (devices.isEmpty()) {
                "已连接的设备"
            } else {
                "已连接的设备（${devices.size}）"
            },
            summary = when {
                devicesLoading -> "正在向服务器要设备清单"
                devicesError != null -> "读取失败：$devicesError\n点这里重试"
                devices.isEmpty() -> "远端还没有设备记录。同步过一次之后这里会列出来"
                else -> buildString {
                    val others = devices.count { !it.isSelf }
                    append(if (others == 0) "只有本机" else "本机 + $others 台其他设备")
                    append("；超过 ${SyncDeviceList.STALE_DAYS_DEFAULT} 天没有新写入的设备可以清理")
                }
            },
        ) {
            if (devicesLoading) return@Preference
            refreshDevices()
        }
        devices.forEach { device ->
            val state = SyncDeviceList.stateOf(device, System.currentTimeMillis())
            val deletable = SyncDeviceList.canDelete(device, System.currentTimeMillis())
            Preference(
                title = buildString {
                    append(SyncDeviceList.shortId(device.deviceId))
                    if (device.isSelf) append(" · 本机")
                },
                summary = buildString {
                    append(stateLabel(state))
                    append(" · ").append(formatBytes(device.opBytes))
                    val seen = SyncDeviceList.lastSeenAt(device, System.currentTimeMillis())
                    append(" · ")
                    append(if (seen == null) "最后写入时间未知" else "最后写入 ${formatTimestamp(seen)}")
                    if (deletable) append("\n点这里清理这台设备")
                },
            ) {
                when {
                    device.isSelf -> toast("本机不能删除")
                    state == SyncDeviceState.UNKNOWN_AGE -> toast("服务器没给写入时间，不提供删除")
                    deletable -> pendingRemoval = device
                }
            }
        }
    }

    pendingRemoval?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text("删除另一台设备？") },
            text = {
                Text(
                    "将删除 ${SyncDeviceList.shortId(target.deviceId)} 在服务器上的同步日志。" +
                        "\n\n那台设备还没有被合并的变更会永久丢失。" +
                        "如果它还在用，下次同步会重新建一份日志，但已经丢掉的历史补不回来。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRemoval = null
                        scope.launch {
                            val failure = runCatching { SyncDevices.remove(target.deviceId, deviceId) }
                                .exceptionOrNull()
                            if (failure != null) {
                                toast("删除失败：${failure.message ?: failure::class.simpleName}")
                                return@launch
                            }
                            toast("已删除 ${SyncDeviceList.shortId(target.deviceId)}")
                            devices = devices.filterNot { it.deviceId == target.deviceId }
                        }
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoval = null }) { Text("取消") }
            },
        )
    }
}

/** 设备状态在列表里的一句话。 */
private fun stateLabel(state: SyncDeviceState): String = when (state) {
    SyncDeviceState.SELF -> "本机"
    SyncDeviceState.ACTIVE -> "活跃"
    SyncDeviceState.STALE -> "已超期"
    SyncDeviceState.UNKNOWN_AGE -> "时间未知"
}

private fun formatBytes(bytes: Long?): String = when {
    bytes == null -> "没有日志文件"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
}

private const val MIN_HANDLING_MILLIS = 700L

/**
 * 把同步摘要里的「N 个冲突待处理」改成剩下的条数。
 *
 * 摘要文本是上一次同步算出来的，用户处理掉一条之后它就过期了；不跟着改的话
 * 会出现「冲突区空了、上面还写着 1 个冲突待处理」这种自相矛盾的界面。
 */
private fun updateConflictCount(summary: String, remaining: Int): String {
    val pattern = Regex("；\\d+ 个冲突待处理")
    return when {
        !pattern.containsMatchIn(summary) -> if (remaining == 0) summary else "$summary；$remaining 个冲突待处理"
        remaining == 0 -> summary.replace(pattern, "")
        else -> summary.replace(pattern, "；$remaining 个冲突待处理")
    }
}

private fun formatTimestamp(ms: Long): String {
    val format = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
    return format.format(java.util.Date(ms))
}

private fun conflictTitle(conflict: SyncConflict): String {
    val slot = conflict.key
    val entity = conflict.entity
    // slot 形如 "favorite|eh:123"，只显示站点和 id，够用户认出来是哪一本
    val readable = slot.substringAfter('|', slot)
    return "$entity · $readable"
}
