package com.hippo.ehviewer.nhentai

import com.ehviewer.core.files.delete
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.mkdirs
import com.ehviewer.core.files.moveTo
import com.hippo.ehviewer.EhApplication.Companion.ktorClient
import com.hippo.ehviewer.util.AppLog
import com.hippo.ehviewer.util.NetStats
import com.hippo.ehviewer.util.copyTo
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.isSuccess
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path
import okio.Path.Companion.toOkioPath
import splitties.init.appCtx

private const val TAG = "NhentaiImages"

/**
 * nhentai 的图片缓存。
 *
 * 不参与下载管理，只是阅读用的磁盘缓存：`cacheDir/nhentai/<galleryId>/<页码>.<ext>`。
 * 服务端支持 Range，但这里一次拉完整张图、写完再原子改名，避免半截文件被解码。
 *
 * 每个请求都往 [NetStats] 记一笔（用途、目标、结果、耗时、字节），
 * 出问题时日志里能直接看出是「没发」「发失败了」还是「发出去被取消」。
 */
object NhentaiImages {
    private val root: Path = appCtx.cacheDir.toOkioPath() / "nhentai"

    fun file(id: Long, index: Int, ext: String): Path = root / "$id" / "${index + 1}.$ext"

    fun extensionOf(path: String): String {
        val ext = NhentaiCdn.normalize(path).substringAfterLast('.', "jpg").lowercase()
        return if (ext.length in 2..5) ext else "jpg"
    }

    suspend fun ensure(id: Long, index: Int, path: String): Path = withContext(Dispatchers.IO) {
        // 整本下载过的直接读本地
        NhentaiDownloads.localPage(id, index, path)?.let { return@withContext it }
        val ext = extensionOf(path)
        val target = file(id, index, ext)
        if (target.exists()) return@withContext target
        download(target, NhentaiCdn.imageCandidates(path), NetStats.KIND_NHENTAI_IMAGE)
    }

    /**
     * 详情页封面。
     *
     * 不走 Coil 的 Ktor fetcher：Cronet 在代理下对这条请求会抛
     * `ERR_HTTP2_PROTOCOL_ERROR`，同一个地址用自建下载器就没问题。
     * 单台图床偶发超时，所以按 i1→i4 依次重试，再退到缩略图服务器，
     * 全挂才返回 null（界面会再回退一次缩略图地址）。
     */
    suspend fun ensureCover(id: Long, path: String, thumbnail: String = ""): Path? = withContext(Dispatchers.IO) {
        runCatching {
            val ext = extensionOf(path)
            val target = root / "$id" / "cover.$ext"
            if (target.exists()) return@runCatching target
            val candidates = buildList {
                addAll(NhentaiCdn.imageCandidates(path))
                if (thumbnail.isNotBlank()) addAll(NhentaiCdn.thumbCandidates(thumbnail))
            }
            download(target, candidates, NetStats.KIND_NHENTAI_COVER)
        }.onFailure {
            if (it is CancellationException) throw it
            AppLog.w(TAG, "cover of $id failed: ${it.displayMessage()}", it)
        }.getOrNull()
    }

    /** 某一页的缩略图，阅读器「先看预览图」用；拿不到返回 null。 */
    suspend fun ensureThumb(id: Long, index: Int, path: String): Path? = withContext(Dispatchers.IO) {
        runCatching {
            val ext = extensionOf(path)
            val target = root / "$id" / "preview-${index + 1}.$ext"
            if (target.exists()) return@runCatching target
            download(target, NhentaiCdn.thumbCandidates(path), NetStats.KIND_NHENTAI_THUMB)
        }.getOrNull()
    }

    internal suspend fun download(target: Path, urls: List<String>, kind: String): Path {
        if (urls.isEmpty()) {
            NetStats.skipped(kind, "没有可用图床")
            throw IOException("No image server available")
        }
        val dir = target.parent ?: root
        dir.mkdirs()
        var last: Throwable? = null
        for (url in urls) {
            val temp = dir / (target.name + ".part")
            val started = NetStats.begin()
            NetStats.request(kind, url)
            try {
                // 全局客户端是 10 秒整包超时（接口够用），但一张原图 2-5MB，
                // 慢网下十几秒很正常。按 10 秒卡会把「慢」判成「失败」，
                // 翻到几十页图床开始限速后就是成片超时，看起来就是彻底不动了。
                val response = ktorClient.get(url) {
                    timeout {
                        requestTimeoutMillis = 90_000
                        connectTimeoutMillis = 15_000
                        socketTimeoutMillis = 30_000
                    }
                }
                if (!response.status.isSuccess()) throw IOException("HTTP ${response.status.value}")
                val bytes = response.bodyAsChannel().copyTo(temp)
                target.delete()
                temp moveTo target
                NetStats.success(kind, url, bytes, started)
                return target
            } catch (throwable: Throwable) {
                temp.delete()
                if (throwable is CancellationException) {
                    NetStats.interrupted(kind, url, started)
                    throw throwable
                }
                NetStats.failure(kind, url, throwable.displayMessage(), started)
                last = throwable
            }
        }
        throw last ?: IOException("No image server available")
    }
}

private fun Throwable.displayMessage(): String = message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName
