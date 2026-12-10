package com.hippo.ehviewer.download.source

import com.ehviewer.core.files.delete
import com.ehviewer.core.files.mkdirs
import com.ehviewer.core.files.moveTo
import com.ehviewer.core.files.openOutputStream
import com.hippo.ehviewer.spider.TEMP_SUFFIX
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.Path
import okio.buffer
import okio.sink

private const val READ_BUFFER = 64L * 1024

/**
 * 非 E 站图片的下载通道。
 *
 * 有意不复用 `SpiderDen.makeHttpCallAndSaveImage`：那条走的是 E 站自己的请求栈
 * （`ehRequest` 的 cookie/域名规则、原图兜底），其它站塞进去只会互相干扰。
 * 这里只做三件事：流式落盘、报进度、拿到完整文件再改名，和 E 站的分片续传互不影响。
 */
internal object DownloadTransfer {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /**
     * 把 [url] 下到 [target]。
     *
     * 先写 `target + ".tmp"`，完整下完再原子改名，所以中断/杀进程留下的只会是临时文件，
     * 不会被下一次续传误认成「这一页已经下好了」。
     *
     * @return 落盘字节数
     */
    suspend fun toFile(
        url: String,
        headers: Map<String, String>,
        target: Path,
        onProgress: (total: Long, done: Long, read: Int) -> Unit = { _, _, _ -> },
    ): Long = withContext(Dispatchers.IO) {
        val parent = target.parent ?: throw IOException("no parent dir for $target")
        parent.mkdirs()
        val part = parent / (target.name + TEMP_SUFFIX)

        val request = Request.Builder().url(url).apply {
            headers.forEach { (key, value) -> header(key, value) }
        }.build()
        var done = 0L
        try {
            client.newCall(request).execute().use { response ->
                // 带状态码抛：上层要区分「令牌过期可换直链」和「500 换什么都没用」
                if (!response.isSuccessful) throw DownloadHttpException(response.code, url)
                val body = response.body
                val total = body.contentLength()
                // Android 的 SystemFileSystem 没实现 sink()（TODO），用 core 的 openOutputStream
                part.openOutputStream().sink().buffer().use { sink ->
                    body.source().use { source ->
                        val buffer = Buffer()
                        while (true) {
                            ensureActive()
                            val read = source.read(buffer, READ_BUFFER)
                            if (read == -1L) break
                            sink.write(buffer, read)
                            done += read
                            onProgress(total, done, read.toInt())
                        }
                    }
                }
                part moveTo target
            }
        } catch (e: Throwable) {
            // 临时文件留着也没用：下一次从零重下比续传半截更可靠（源站不一定支持 Range）
            part.delete()
            throw e
        }
        done
    }
}
