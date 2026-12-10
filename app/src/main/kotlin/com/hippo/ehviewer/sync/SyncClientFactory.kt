package com.hippo.ehviewer.sync

import com.ehviewer.core.sync.DavCredentials
import com.ehviewer.core.sync.WebDavClient
import com.hippo.ehviewer.Settings
import java.util.UUID

/**
 * 从设置造一个 WebDAV 客户端。
 *
 * 抽出来是因为现在有两个调用方：一次同步（[SyncRunner]）和设备管理（[SyncDevices]）。
 * 以前这段构造只写在 SyncRunner 里，设备管理再抄一遍就会出现「一处改了超时、另一处没改」。
 *
 * 内部自己取 `Settings.snapshot()`，不接受快照参数：快照的类型是 easydatastore 的
 * `PrefDelegate` 重载，从外面传进来会让每个调用点都要多写一层类型，得不偿失。
 */
object SyncClientFactory {
    /** 最多重试 2 次（含首次共 3 次），指数退避 1s/2s：别让 WorkManager 一次任务卡半小时。 */
    private const val MAX_ATTEMPTS = 3
    private const val BASE_DELAY_MS = 1_000L

    /**
     * @param transport 只在测量/测试时替换（`SyncHarnessTest#syncStats` 用录制层统计请求数和字节数）。
     *   生产调用不传，走 [OkHttpDavTransport]。
     */
    suspend fun create(transport: com.ehviewer.core.sync.DavTransport = OkHttpDavTransport()): WebDavClient {
        val snapshot = Settings.snapshot()
        val url = snapshot[Settings.webDavUrl].trim()
        if (url.isEmpty()) error("请先填写 WebDAV 服务器地址")
        val user = snapshot[Settings.webDavUser].trim()
        val password = SyncSecretStore.load()
        if (user.isNotEmpty() && password == null) error("密码没有保存成功，请重新填写")
        return WebDavClient(
            baseUrl = url,
            transport = transport,
            credentials = if (user.isEmpty()) null else DavCredentials(user, password.orEmpty()),
            maxAttempts = MAX_ATTEMPTS,
            baseDelayMs = BASE_DELAY_MS,
        )
    }

    /** 远端根目录，去掉首尾斜杠；没填就用默认值。 */
    suspend fun rootOf(): String = Settings.snapshot()[Settings.webDavRoot].trim('/').ifEmpty { "ehviewer-pro" }

    /**
     * 本机设备 id。设置里还没有就生成一个并落盘——同步和设备列表用的是同一个 id，
     * 两边各自生成会让列表里凭空多出一台「自己」。
     */
    suspend fun deviceIdOf(): String {
        Settings.snapshot()[Settings.webDavDeviceId]?.takeIf { it.isNotBlank() }?.let { return it }
        val generated = UUID.randomUUID().toString()
        Settings.withMutableSnapshot { it[Settings.webDavDeviceId] = generated }
        return generated
    }
}
