@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hippo.ehviewer.ios.net

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CancellationException
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUserDomainMask
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputs
import platform.posix.getenv

/**
 * iOS 侧诊断日志，写到 Documents/ios-diag.log（和 MainViewController 那个文件同一个）。
 * 真机可以从「文件」App 里取出来，CI 里靠 simctl get_app_container 拷出来。
 *
 * 只在 `DSH_DIAG=1` 时由 [LoggingSourceHttp] 写入，正式运行不留痕迹。
 */
object DiagLog {
    private val enabled: Boolean = getenv("DSH_DIAG")?.toKString() == "1"

    private val path: String by lazy {
        val dirs = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true)
        val dir = dirs.firstOrNull() as? String ?: NSTemporaryDirectory()
        "$dir/ios-diag.log"
    }

    fun append(line: String) {
        if (!enabled) return
        val file = fopen(path, "a") ?: return
        fputs("$line\n", file)
        fclose(file)
    }
}

/**
 * 包一层请求日志：记录每条 hitomi 请求的 URL、状态、耗时、字节数和异常。
 *
 * 为什么需要它：core 在失败时把单条异常吞掉（列表里删掉的单本不该影响整页），
 * 设备上又拿不到 Kotlin 的日志，所以「25 本只出 1 本」这种问题只能靠这层看。
 */
class LoggingSourceHttp(private val delegate: SourceHttp) : SourceHttp {

    override suspend fun get(
        url: String,
        headers: Map<String, String>,
        range: LongRange?,
    ): SourceResponse {
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        try {
            val response = delegate.get(url, headers, range)
            DiagLog.append(
                "[http] ${range?.let { "range=$it " } ?: ""}${response.status} " +
                    "${response.body.size}B ${started.elapsedNow().inWholeMilliseconds}ms $url",
            )
            return response
        } catch (e: CancellationException) {
            throw e
        } catch (e: SourceException) {
            DiagLog.append(
                "[http] ERR ${started.elapsedNow().inWholeMilliseconds}ms " +
                    "${e::class.simpleName}: ${e.message} $url",
            )
            throw e
        } catch (t: Throwable) {
            DiagLog.append(
                "[http] ERR ${started.elapsedNow().inWholeMilliseconds}ms " +
                    "${t::class.simpleName}: ${t.message} $url",
            )
            throw t
        }
    }

    /**
     * POST：picacg 的登录/搜索。
     *
     * **不打印 body**——登录请求里是明文密码，搜索关键词也属于用户内容。
     * 只记长度和状态码，够定位「发没发出去、被怎么回了」。
     */
    override suspend fun post(
        url: String,
        headers: Map<String, String>,
        body: ByteArray,
    ): SourceResponse {
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        try {
            val response = delegate.post(url, headers, body)
            DiagLog.append(
                "[http] POST ${response.status} ${response.body.size}B " +
                    "${started.elapsedNow().inWholeMilliseconds}ms req=${body.size}B $url",
            )
            return response
        } catch (e: CancellationException) {
            throw e
        } catch (e: SourceException) {
            DiagLog.append(
                "[http] POST ERR ${started.elapsedNow().inWholeMilliseconds}ms " +
                    "${e::class.simpleName}: ${e.message} $url",
            )
            throw e
        } catch (t: Throwable) {
            DiagLog.append(
                "[http] POST ERR ${started.elapsedNow().inWholeMilliseconds}ms " +
                    "${t::class.simpleName}: ${t.message} $url",
            )
            throw t
        }
    }
}
