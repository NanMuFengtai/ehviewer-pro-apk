package com.hippo.ehviewer.htmanga

import com.ehviewer.core.files.exists
import com.ehviewer.core.source.SourceImage
import com.hippo.ehviewer.util.AppLog
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path
import okio.Path.Companion.toOkioPath
import splitties.init.appCtx

private const val TAG = "HtmangaImages"

/**
 * 绅士漫画的正文页缓存。
 *
 * 每页落到 `cacheDir/htmanga/<galleryId>/<页号>.<ext>`，先写 `.part` 再改名。
 * 图片 URL 带按天有效的 verify 签名，所以这里只缓存**字节**，不缓存 URL：
 * 换天以后 URL 会失效，由阅读器重新拉一次 detail 拿到新签名。
 */
object HtmangaImages {
    private val root: Path = appCtx.cacheDir.toOkioPath() / "htmanga"

    fun pageFile(galleryId: String, index: Int, url: String): Path {
        val ext = extensionOf(url)
        return root / galleryId / "${index + 1}.$ext"
    }

    fun localPage(galleryId: String, index: Int, url: String): Path? = pageFile(galleryId, index, url).takeIf { it.exists() }

    /** 下载目录优先，其次阅读缓存。阅读器只认这个。 */
    fun resolvePage(galleryId: String, index: Int, url: String): Path = HtmangaDownloads.localPage(galleryId, index, url) ?: pageFile(galleryId, index, url)

    suspend fun ensure(galleryId: String, index: Int, image: SourceImage): Path = withContext(Dispatchers.IO) {
        // 正式下载过就直接读下载目录，不再走网络（签名过期也无所谓）
        HtmangaDownloads.localPage(galleryId, index, image.primaryUrl)?.let { return@withContext it }
        val target = pageFile(galleryId, index, image.primaryUrl)
        if (target.exists()) return@withContext target
        val bytes = download(image)
        val file = target.toFile()
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        part.writeBytes(bytes)
        if (!part.renameTo(file)) {
            file.delete()
            if (!part.renameTo(file)) {
                part.copyTo(file, overwrite = true)
                part.delete()
            }
        }
        target
    }

    private suspend fun download(image: SourceImage): ByteArray {
        var last: Throwable? = null
        for (url in image.urls) {
            try {
                return HtmangaHttp.bytes(url)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                last = e
                AppLog.w(TAG, "download $url failed: ${e.message}", e)
            }
        }
        throw last ?: IOException("wnacg 图片地址为空")
    }

    /** 从 URL 猜扩展名；猜不到就 webp（站点现在全量 webp）。 */
    internal fun extensionOf(url: String): String {
        val name = url.substringAfterLast('/').substringBefore('?')
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext.takeIf { it in setOf("webp", "jpg", "jpeg", "png", "gif") } ?: "webp"
    }
}
