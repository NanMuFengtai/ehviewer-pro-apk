package com.hippo.ehviewer.sync

import com.ehviewer.core.sync.DavCredentials
import com.ehviewer.core.sync.DavException
import com.ehviewer.core.sync.WebDavClient
import com.hippo.ehviewer.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 「测试连接」：填完地址账号先别急着同步，先确认三件事——
 * 地址通不通、认证过不过、根目录能不能写。
 *
 * 写权限用「建一个临时集合再删掉」来验，比 PROPPATCH 兼容性好（很多服务端禁了 PROPPATCH）。
 */
object SyncTestConnection {
    data class Result(
        val ok: Boolean,
        /** 成功时显示的服务器信息，失败时是原因 */
        val message: String,
        val serverKind: String = "",
        val writable: Boolean = false,
        val latencyMs: Long = 0,
    )

    private const val PROBE_DIR = ".ehviewer-pro-write-probe"

    suspend fun run(): Result = withContext(Dispatchers.IO) {
        val snapshot = Settings.snapshot()
        val url = snapshot[Settings.webDavUrl].trim()
        if (url.isEmpty()) return@withContext Result(false, "请先填写服务器地址")
        val user = snapshot[Settings.webDavUser].trim()
        val password = SyncSecretStore.load()
        if (user.isNotEmpty() && password == null) {
            return@withContext Result(false, "密码没有保存成功，请重新填写")
        }
        val root = snapshot[Settings.webDavRoot].trim('/').ifEmpty { "ehviewer-pro" }
        val client = WebDavClient(
            baseUrl = url,
            transport = OkHttpDavTransport(),
            credentials = if (user.isEmpty()) null else DavCredentials(user, password.orEmpty()),
            maxAttempts = 2,
        )

        val started = System.currentTimeMillis()
        val serverKind = probe(client, root, url)
        if (serverKind is Failure) {
            return@withContext Result(false, serverKind.reason, latencyMs = System.currentTimeMillis() - started)
        }
        val kind = (serverKind as Success).value

        // 根目录存在就先试着在里面建探针；不存在就直接建根目录（顺便验证可写）
        val writable = runCatching {
            client.ensureCollection("$root/$PROBE_DIR")
            client.delete("$root/$PROBE_DIR")
            true
        }.getOrElse { false }

        Result(
            ok = true,
            message = if (writable) "连接正常，根目录可写" else "连接正常，但根目录不可写（检查目录权限）",
            serverKind = kind,
            writable = writable,
            latencyMs = System.currentTimeMillis() - started,
        )
    }

    private sealed interface Probe
    private data class Success(val value: String) : Probe
    private data class Failure(val reason: String) : Probe

    /** PROPFIND depth=0 探测；返回服务器标识，失败返回给人看的文案。 */
    private suspend fun probe(client: WebDavClient, root: String, url: String): Probe = try {
        client.list(root, depth = 0)
        Success(describe(url))
    } catch (e: DavException) {
        when (e.kind) {
            // 根目录不存在**不是**连接失败：首次配置时它本来就不在，同步会自动建。
            // 以前这里返回 Failure，结果「设置同步」向导第 2 步永远过不去——
            // 地址对、认证过、就是目录还没建，用户卡在这一步走不到首次同步。
            DavException.Kind.NOT_FOUND -> Success(describe(url) + "（根目录还不存在，同步时会建）")
            else -> Failure(
                when (e.kind) {
                    DavException.Kind.UNAUTHORIZED -> "认证失败（HTTP ${e.status}）：检查用户名密码"
                    DavException.Kind.RATE_LIMITED -> "服务端限流（HTTP ${e.status}），稍后再试"
                    DavException.Kind.SERVER -> "服务端错误（HTTP ${e.status}）"
                    DavException.Kind.NETWORK -> "网络不通：${e.message}"
                    else -> "连接失败：${e.message}"
                },
            )
        }
    } catch (e: Throwable) {
        Failure("连接失败：${e.message ?: e.javaClass.simpleName}")
    }

    /**
     * 服务器类型：WebDAV 没有统一的能力发现端点，按地址猜一个给用户看个明白。
     * 真连上了再猜错也只是显示问题，不影响同步。
     */
    private fun describe(url: String): String = when {
        url.contains("remote.php/dav", ignoreCase = true) -> "Nextcloud / ownCloud"
        url.contains(":5005", ignoreCase = true) || url.contains(":5006", ignoreCase = true) ->
            "群晖 WebDAV Server"
        url.contains("dav", ignoreCase = true) -> "WebDAV"
        else -> "WebDAV（PROPFIND 正常）"
    }
}
