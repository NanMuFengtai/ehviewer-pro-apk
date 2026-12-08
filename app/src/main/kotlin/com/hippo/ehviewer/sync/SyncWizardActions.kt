package com.hippo.ehviewer.sync

import com.ehviewer.core.sync.SyncReport
import com.hippo.ehviewer.Settings

/**
 * 向导三步的动作。
 *
 * UI（[com.hippo.ehviewer.ui.settings.SyncWizardDialog]）和 instrument 入口
 * （`SyncWizardHarnessTest`）都调这里，**不各写一份**：
 * 两条路各写一遍，早晚出现「UI 会存密码、harness 不会」这种只在一处复现的差异。
 */
object SyncWizardActions {
    /** 第 1 步：把地址/账号落盘（密码进系统密钥库，不进 DataStore）。 */
    suspend fun saveConnection(address: String, user: String, password: String) {
        Settings.withMutableSnapshot {
            it[Settings.webDavUrl] = DavAddress.normalize(address)
            it[Settings.webDavUser] = user.trim()
        }
        if (password.isNotEmpty()) {
            SyncSecretStore.save(password)
        }
    }

    /** 第 2 步：测试连接（会建/删一个临时探针目录验写权限）。 */
    suspend fun testConnection(): SyncTestConnection.Result = SyncTestConnection.run()

    /** 第 3 步：首次同步。会顺带把 deviceId / maxSeq / lastSyncAt 写好。 */
    suspend fun firstSync(): SyncReport = SyncRunner.run()

    /** 三步跑完之后，设置页该显示的三样东西。 */
    suspend fun snapshot(): WizardSnapshot {
        val snapshot = Settings.snapshot()
        return WizardSnapshot(
            deviceId = snapshot[Settings.webDavDeviceId],
            maxSeq = snapshot[Settings.webDavMaxSeq],
            lastSyncAt = snapshot[Settings.webDavLastSyncAt],
            lastResult = snapshot[Settings.webDavLastResult],
        )
    }
}

data class WizardSnapshot(
    val deviceId: String?,
    val maxSeq: Long,
    val lastSyncAt: Long,
    val lastResult: String?,
) {
    /** 三个 key 都初始化好了——「设置页不再显示一堆 0」。 */
    val initialized: Boolean
        get() = !deviceId.isNullOrBlank() && maxSeq > 0 && lastSyncAt > 0
}
