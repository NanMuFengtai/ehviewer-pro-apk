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
        /**
         * 根目录探测那一刻是否已经存在。
         *
         * 单独一个字段而不是拼进 [message]/[serverKind]：首次配置时根目录本来就不在，
         * 这是**正常状态**，不该和「不可写」混成一句话。之前 `probe()` 把
         * 「（根目录还不存在，同步时会建）」塞进 `serverKind`，而显示用的 `message`
         * 末尾又重拼成「根目录不可写（检查目录权限）」——用户照着去改权限，
         * 其实只是目录还没建。
         */
        val rootExists: Boolean = true,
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
        val probe = probe(client, root, url)
        if (probe is Failure) {
            return@withContext Result(false, probe.reason, latencyMs = System.currentTimeMillis() - started)
        }
        val success = probe as Success
        val rootExists = success.rootExists

        // 根目录存在就先试着在里面建探针；不存在就直接建根目录（顺便验证可写）。
        // 失败时把原因留下来——「不可写」和「这一级目录根本不存在」是两码事，
        // 前者去改权限，后者要去服务端把目录建出来或换个地址。
        var writeFailure: String? = null
        val writable = runCatching {
            client.ensureCollection("$root/$PROBE_DIR")
            client.delete("$root/$PROBE_DIR")
            true
        }.getOrElse { e ->
            writeFailure = (e as? DavException)?.message?.takeIf { it.isNotBlank() }
                ?: e.message?.takeIf { it.isNotBlank() }
                ?: e.javaClass.simpleName
            false
        }

        Result(
            ok = true,
            // 四种组合分开说：根目录在不在、写不写得进，下一步完全不同。
            message = messageFor(rootExists, writable, writeFailure),
            serverKind = success.serverKind,
            writable = writable,
            rootExists = rootExists,
            latencyMs = System.currentTimeMillis() - started,
        )
    }

    /**
     * 探测结果 → 给用户看的一句话。抽成纯函数是为了能单测四种组合，
     * 不用真的连一个「根目录不存在且父目录也不存在」的服务器。
     */
    internal fun messageFor(rootExists: Boolean, writable: Boolean, writeFailure: String? = null): String = when {
        rootExists && writable -> "连接正常，根目录可写"
        !rootExists && writable -> "连接正常，根目录还不存在，首次同步会自动创建"
        // 根目录在、但写不进去：这才是权限问题
        rootExists && !writable -> "连接正常，但根目录不可写：${writeFailure ?: "未知原因"}。检查目录权限"
        // 根目录不在、也建不出来：地址里那一级目录本身不存在，同步一定会失败
        else ->
            "连接正常，但地址里这一级目录不存在、也建不出来：${writeFailure ?: "未知原因"}。" +
                "先在服务端把它建好，或者换一个已存在的路径——这个地址直接同步会失败"
    }

    /**
     * 网络失败原文 → 给人看的一句话。
     *
     * 最常踩的是 Android 明文策略：正式包 `cleartextTrafficPermitted=false`，
     * 用户照着向导里的示例填 `http://192.168.1.10:8080/dav`，拿到的是
     * 「CLEARTEXT communication to … not permitted by network security policy」。
     * 那是**安全策略在生效**，不是网络断了、也不是用户名密码错；原文照抄出去
     * 只会让人去查 Wi-Fi 和路由器（1.0.108 实测就这么显示的）。
     */
    internal fun networkFailureText(raw: String?): String {
        val text = raw.orEmpty()
        return if (text.contains("cleartext", ignoreCase = true)) {
            "这个地址是 http，正式版只允许 https（安全策略禁止明文流量）。" +
                "请在服务端启用 https，或把地址换成 https://…"
        } else {
            "网络不通：$text"
        }
    }

    private sealed interface Probe
    private data class Success(val serverKind: String, val rootExists: Boolean) : Probe
    private data class Failure(val reason: String) : Probe

    /** PROPFIND depth=0 探测；返回服务器标识与根目录是否存在，失败返回给人看的文案。 */
    private suspend fun probe(client: WebDavClient, root: String, url: String): Probe = try {
        client.list(root, depth = 0)
        Success(describe(url), rootExists = true)
    } catch (e: DavException) {
        when (e.kind) {
            // 根目录不存在**不是**连接失败：首次配置时它本来就不在，同步会自动建。
            // 以前这里返回 Failure，结果「设置同步」向导第 2 步永远过不去——
            // 地址对、认证过、就是目录还没建，用户卡在这一步走不到首次同步。
            //
            // 但「能自动建」**只在这条地址的上一级存在时成立**：
            // `ensureCollection` 只从 root 的第一段开始建，baseUrl 自己的路径部分
            // （比如 `http://host/qa-root-xyz` 里的 `qa-root-xyz`）它不管。
            // 那一级不存在的话 MKCOL 会 409「父目录不存在」——这条由调用方的
            // `writable` 探测兜住，文案会区分开，别在这里假装一定能建。
            DavException.Kind.NOT_FOUND -> Success(describe(url), rootExists = false)
            else -> Failure(
                when (e.kind) {
                    DavException.Kind.UNAUTHORIZED -> "认证失败（HTTP ${e.status}）：检查用户名密码"
                    DavException.Kind.RATE_LIMITED -> "服务端限流（HTTP ${e.status}），稍后再试"
                    DavException.Kind.SERVER -> "服务端错误（HTTP ${e.status}）"
                    DavException.Kind.NETWORK -> networkFailureText(e.message)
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
