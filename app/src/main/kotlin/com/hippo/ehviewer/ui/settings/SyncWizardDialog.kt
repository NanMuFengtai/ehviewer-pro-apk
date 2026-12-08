package com.hippo.ehviewer.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.sync.DavAddress
import com.hippo.ehviewer.sync.SyncRunner
import com.hippo.ehviewer.sync.SyncSecretStore
import com.hippo.ehviewer.sync.SyncTestConnection
import com.hippo.ehviewer.sync.SyncWizardState
import com.hippo.ehviewer.sync.SyncWizardState.Step
import kotlinx.coroutines.launch

/**
 * 「设置同步」三步向导。
 *
 * 为什么要有它：设置页那一堆输入项（地址、账号、密码、根目录、历史上限）里，
 * 只有前三个是必填的，后两个普通用户根本不知道填什么；而地址填错（把网页地址填进来）
 * 只会在同步时变成一个看不懂的 405。
 *
 * 三步：地址 → 测试连接 → 首次同步。每步失败就停在原地给原因和「重试」，
 * 不往下跳——跳过去用户会以为已经配好了。
 *
 * 第三步跑完，`deviceId` / `maxSeq` / `lastSyncAt` 都由 `SyncRunner` 写好，
 * 设置页不会再显示一堆 0。
 */
@Composable
fun SyncWizardDialog(onDismiss: () -> Unit) {
    var state by remember { mutableStateOf(SyncWizardState()) }
    val scope = rememberCoroutineScope()

    // 预填现有设置：用户可能只是来改个地址，不该让他重打一遍
    LaunchedEffect(Unit) {
        val snapshot = Settings.snapshot()
        state = state.withInput(
            address = snapshot[Settings.webDavUrl],
            user = snapshot[Settings.webDavUser],
        )
    }

    suspend fun saveConnectionSettings() {
        Settings.withMutableSnapshot {
            it[Settings.webDavUrl] = DavAddress.normalize(state.address)
            it[Settings.webDavUser] = state.user.trim()
        }
    }

    fun testConnection() = scope.launch {
        state = state.testing()
        saveConnectionSettings()
        if (state.password.isNotEmpty()) {
            runCatching { SyncSecretStore.save(state.password) }
        }
        val result = runCatching { SyncTestConnection.run() }
        state = if (result.isSuccess) {
            val r = result.getOrThrow()
            state.tested(r.ok, r.message + if (r.latencyMs > 0) "（${r.latencyMs} ms）" else "")
        } else {
            state.tested(false, "连接失败：${result.exceptionOrNull()?.message}")
        }
    }

    fun runFirstSync() = scope.launch {
        state = state.syncing()
        saveConnectionSettings()
        val result = runCatching { SyncRunner.run() }
        state = if (result.isSuccess) {
            val report = result.getOrThrow()
            state.synced(
                true,
                "同步完成：推 ${report.pushedOps} 条、拉 ${report.pulledOps} 条、" +
                    "合并 ${report.appliedRecords} 条（共 ${report.devices} 台设备）",
            )
        } else {
            state.synced(false, "同步失败：${result.exceptionOrNull()?.message}")
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(modifier = Modifier.padding(20.dp).verticalScroll(rememberScrollState())) {
                Text(text = "设置同步", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "第 ${stepNumber(state.step)}/3 步 · ${stepLabel(state.step)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))

                when (state.step) {
                    Step.ADDRESS -> AddressStep(state) { state = it }
                    Step.TEST -> TestStep(state, onTest = { testConnection() })
                    Step.SYNC -> SyncStep(state, onSync = { runFirstSync() })
                    Step.DONE -> DoneStep(state)
                }

                Spacer(Modifier.height(16.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = onDismiss) { Text("关闭") }
                    Spacer(Modifier.width(8.dp))
                    if (state.step != Step.ADDRESS && state.step != Step.DONE && !state.busy) {
                        TextButton(onClick = { state = state.back() }) { Text("上一步") }
                    }
                    Spacer(Modifier.weight(1f))
                    when (state.step) {
                        Step.ADDRESS -> Button(
                            onClick = { state = state.goTest() },
                            enabled = state.canTest,
                        ) { Text("下一步") }
                        Step.TEST -> Button(
                            onClick = { state = state.goSync() },
                            enabled = state.canSync,
                        ) { Text("下一步") }
                        Step.SYNC, Step.DONE -> Unit
                    }
                }
            }
        }
    }
}

private fun stepNumber(step: Step): Int = when (step) {
    Step.ADDRESS -> 1
    Step.TEST -> 2
    Step.SYNC -> 3
    Step.DONE -> 3
}

private fun stepLabel(step: Step): String = when (step) {
    Step.ADDRESS -> "填地址"
    Step.TEST -> "测试连接"
    Step.SYNC -> "首次同步"
    Step.DONE -> "完成"
}

@Composable
private fun AddressStep(state: SyncWizardState, onChange: (SyncWizardState) -> Unit) {
    Column {
        OutlinedTextField(
            value = state.address,
            onValueChange = { onChange(state.withInput(address = it)) },
            singleLine = true,
            isError = state.addressError != null,
            label = { Text("服务器地址") },
            modifier = Modifier.fillMaxWidth(),
        )
        state.addressError?.let {
            Spacer(Modifier.height(4.dp))
            Text(text = it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(12.dp))
        Text(text = "常见服务的地址形状（点一下填入）：", style = MaterialTheme.typography.bodySmall)
        DavAddress.examples.forEach { (name, example) ->
            Text(
                text = "$name  ·  $example",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onChange(state.withInput(address = example)) }
                    .padding(vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = state.user,
            onValueChange = { onChange(state.withInput(user = it)) },
            singleLine = true,
            label = { Text("用户名（不需要认证可留空）") },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = state.password,
            onValueChange = { onChange(state.withInput(password = it)) },
            singleLine = true,
            label = { Text("密码 / 应用密码") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun TestStep(state: SyncWizardState, onTest: () -> Unit) {
    Column {
        Text(text = DavAddress.normalize(state.address), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(12.dp))
        Button(onClick = onTest, enabled = !state.busy) {
            Text(
                if (state.testOk == true) {
                    "重新测试"
                } else if (state.busy) {
                    "正在测试…"
                } else {
                    "测试连接"
                },
            )
        }
        state.testMessage?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = if (state.testOk == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
        }
        if (state.testOk == true) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "连接没问题，下一步会做第一次同步（把本机的画廊、收藏、进度、历史推上去）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SyncStep(state: SyncWizardState, onSync: () -> Unit) {
    Column {
        Button(onClick = onSync, enabled = !state.busy) {
            Text(if (state.busy) "正在同步…" else "开始首次同步")
        }
        state.syncMessage?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = if (state.syncOk == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun DoneStep(state: SyncWizardState) {
    Column {
        Text(text = "设置完成", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            text = state.syncMessage ?: "已启用同步。之后可以在设置页点「立即同步」，或等 App 自动同步。",
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "密码存在系统密钥库里，不会进数据库、也不会打日志。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
