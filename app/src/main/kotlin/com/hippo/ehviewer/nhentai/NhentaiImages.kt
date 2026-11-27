package com.hippo.ehviewer.nhentai

import com.ehviewer.core.files.delete
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.mkdirs
import com.ehviewer.core.files.moveTo
import com.hippo.ehviewer.ktor.CHROME_MOBILE_USER_AGENT
import com.hippo.ehviewer.util.AppLog
import com.hippo.ehviewer.util.NetStats
import com.hippo.ehviewer.util.copyTo
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.Path
import okio.Path.Companion.toOkioPath
import splitties.init.appCtx

private const val TAG = "NhentaiImages"

/** 单张图的最长等待时间（协程级，与网络引擎无关）。慢网大图留足余量，但绝不无限等。 */
private const val REQUEST_TIMEOUT_MS = 60_000L

/** 备用图床的超时：第一个都超时了，镜像大概率也不通，别让一页拖几分钟。 */
private const val RETRY_TIMEOUT_MS = 15_000L

/** 等响应头的最长时间。连接建立成功却一直不给状态码，多半链路有问题，10 秒足够判断。 */
private const val HEADER_TIMEOUT_MS = 10_000L

/**
 * 断流判定：连续这么久一个字节都没收到，就掐掉重发。
 *
 * 这是「卡住」和「慢」的分界：只要字节还在增长，多慢都继续等；
 * 5 秒一个字节都不来，这条连接基本已经废了，重发一次通常立刻就好
 * （用户手动退出阅读器再进能恢复，就是这个道理，这里把它自动化）。
 */
private const val STALL_TIMEOUT_MS = 5_000L

/** 下载跑满这么久之后才开始看速率，避免刚连上就误判。 */
private const val SLOW_WATCH_MS = 10_000L

/**
 * 单条连接低于这个速率就认为被限死了。
 *
 * 4 路并发下，总带宽 24 KB/s 才够每路 6 KB/s。比这还慢的话，一张 100 KB 的图
 * 要 17 秒以上才出得来，用户看到的就是「一直在转圈但永远不出图」。
 * 这种连接字节一直在挤，断流检测抓不到，只能靠速率判断。
 * 换一条连接通常能拿到新的 TCP 窗口，或者换到没被限速的 CDN 节点。
 */
private const val MIN_SPEED_BYTES_PER_SEC = 6.0 * 1024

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

    /**
     * 图片专用客户端。
     *
     * 不用全局的 ktorClient：那台默认走 Cronet，而 Cronet 过代理时对 HTTP/2 有已知问题
     * （同一个地址会抛 `net::ERR_HTTP2_PROTOCOL_ERROR`，更糟的是握手后干脆不返回响应头）。
     * 图片是纯二进制下载，不需要 cookie、不需要拦截器，用 OkHttp 最稳；
     * OkHttp 自身的 readTimeout 覆盖「等响应头」这一阶段，不会像 Cronet 那样无限挂住。
     */
    private val imageClient: HttpClient by lazy {
        HttpClient(OkHttp) {
            engine {
                config {
                    connectTimeout(15, TimeUnit.SECONDS)
                    readTimeout(60, TimeUnit.SECONDS)
                    retryOnConnectionFailure(true)
                }
            }
            install(HttpTimeout) {
                requestTimeoutMillis = REQUEST_TIMEOUT_MS
                connectTimeoutMillis = 15_000
                socketTimeoutMillis = 30_000
            }
            // 图床会检查 UA，没带就是 403；和全局客户端保持同一个
            defaultRequest {
                header(HttpHeaders.UserAgent, CHROME_MOBILE_USER_AGENT)
            }
        }
    }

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
        // 第一个域名给足时间（慢网大图），后面几个是同一个 CDN 的镜像，
        // 第一个都超时了后面大概率也不通，给短一点，免得一页卡掉好几分钟。
        for ((attempt, url) in urls.withIndex()) {
            val budget = if (attempt == 0) REQUEST_TIMEOUT_MS else RETRY_TIMEOUT_MS
            // 只有第一次尝试才做「太慢」判定：掐过一次之后就算还慢也老实等完，
            // 否则总带宽本来就低的时候会陷入无限重发，永远出不来图。
            val allowSlowReject = attempt == 0
            var slowRejected = false
            val temp = dir / (target.name + ".part")
            val started = NetStats.begin()
            NetStats.request(kind, url)
            try {
                // 注意：这里必须用协程超时兜底，不能只信 ktor 的 timeout {}。
                // Cronet 引擎声明支持 HttpTimeout，但实际只实现了 socketTimeout，
                // 而且只在「已经收到响应头、正在读 body」时才生效。如果服务器握手后
                // 一直不返回响应头，onResponseStarted 永远不触发，请求就永久挂起，
                // 把下载槽位占死——表现就是下到二十几张之后彻底没动静，没有失败、
                // 没有流量、也没有新请求。withTimeout 与网络引擎无关，一定会回来。
                val bytes = withTimeout(budget) {
                    // 等响应头单独卡 10 秒：连上了却一直不返回状态码的那种，
                    // 读超时都未必拦得住
                    val response = withTimeout(HEADER_TIMEOUT_MS) {
                        imageClient.get(url) {
                            timeout {
                                requestTimeoutMillis = budget
                                connectTimeoutMillis = 15_000
                                socketTimeoutMillis = 30_000
                            }
                        }
                    }
                    if (!response.status.isSuccess()) throw IOException("HTTP ${response.status.value}")
                    val totalBytes = response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: -1L
                    // 两层判定，缺一不可：
                    // 1) 断流：连续 5 秒一个字节都没来 → 卡死
                    // 2) 太慢：跑了 10 秒以上，平均速率还低于 6 KB/s → 这条连接被限死了，
                    //    虽然一直在挤数据，但按这个速度这张图要几分钟才出得来，等于没加载。
                    //    只对每张图的第一次尝试判定，重发之后就算慢也老实等，避免死循环重发。
                    val check: (Long, Long) -> Boolean = { downloaded, elapsed ->
                        var keepGoing = true
                        if (allowSlowReject && totalBytes > 0 && elapsed >= SLOW_WATCH_MS) {
                            val speed = downloaded * 1000.0 / elapsed
                            if (speed < MIN_SPEED_BYTES_PER_SEC) {
                                val percent = (downloaded * 100 / totalBytes).coerceIn(0, 100)
                                AppLog.w(
                                    TAG,
                                    "${target.name} 已下 $percent%（${elapsed / 1000}s），" +
                                        "速率 ${(speed / 1024).toInt()} KB/s，判定太慢，换连接重发",
                                )
                                slowRejected = true
                                keepGoing = false
                            }
                        }
                        keepGoing
                    }
                    response.bodyAsChannel().copyTo(temp, STALL_TIMEOUT_MS, check)
                }
                target.delete()
                temp moveTo target
                NetStats.success(kind, url, bytes, started)
                return target
            } catch (timeout: TimeoutCancellationException) {
                // 超时是失败，不是用户取消。如果当成 CancellationException 往上抛，
                // 调用方会理解成「翻页翻走了」而静默收场，页就再也补不回来了。
                temp.delete()
                val reason = if (slowRejected) "太慢，已换连接" else "超时 ${budget / 1000}s"
                NetStats.failure(kind, url, reason, started)
                last = IOException(reason)
            } catch (throwable: Throwable) {
                temp.delete()
                if (throwable is CancellationException) {
                    NetStats.interrupted(kind, url, started)
                    throw throwable
                }
                val reason = if (slowRejected) "太慢，已换连接" else throwable.displayMessage()
                NetStats.failure(kind, url, reason, started)
                last = throwable
            }
        }
        throw last ?: IOException("No image server available")
    }
}

private fun Throwable.displayMessage(): String = message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName
