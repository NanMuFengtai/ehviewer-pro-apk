package com.hippo.ehviewer.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.sync.SyncSecretStore
import com.hippo.ehviewer.sync.SyncWorker
import kotlinx.coroutines.launch

/**
 * WebDAV 同步设置（M1，手动触发）。
 *
 * 放这里而不是做成独立页面：M1 只验证同步链路，字段就三个，等自动同步/冲突提示上来再拆页面。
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
    var status by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        val snapshot = Settings.snapshot()
        url = snapshot[Settings.webDavUrl]
        user = snapshot[Settings.webDavUser]
        hasPassword = SyncSecretStore.hasPassword()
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
                androidx.work.WorkInfo.State.SUCCEEDED -> status = "同步完成"
                androidx.work.WorkInfo.State.FAILED -> status = "同步失败：检查地址、账号和目录权限"
                androidx.work.WorkInfo.State.BLOCKED -> status = "等待前一个任务…"
                else -> Unit
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        com.hippo.ehviewer.ui.settings.Preference(title = "WebDAV 同步", summary = "第一版只做手动同步：收藏、画廊、阅读进度、历史（最近 500 条）")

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
            title = if (busy) "正在同步…" else "立即同步",
            summary = status.ifEmpty { "点一下就把本机日志推上去、再把所有设备的合并下来" },
        ) {
            if (busy) return@Preference
            busy = true
            status = "已排队"
            SyncWorker.enqueue(context)
            toast("已开始同步，切走也不会中断")
        }
    }
}
