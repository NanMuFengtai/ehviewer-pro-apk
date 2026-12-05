package com.hippo.ehviewer.hitomi

import android.util.LruCache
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

private const val TAG = "HitomiImages"

/**
 * hitomi 的图片缓存。
 *
 * 正文页落到 `cacheDir/hitomi/<galleryId>/<页号>.webp`，下载先写 `.part` 再改名，
 * 阅读器只认最终文件；列表/详情的封面走内存 LRU，不占磁盘。
 */
object HitomiImages {
    private val root: Path = appCtx.cacheDir.toOkioPath() / "hitomi"

    fun pageFile(galleryId: String, index: Int): Path = root / galleryId / "${index + 1}.webp"

    fun localPage(galleryId: String, index: Int): Path? =
        pageFile(galleryId, index).takeIf { it.exists() }

    /** 拿一页的本地文件；没有就按 [image] 的 URL 和头下载。 */
    suspend fun ensure(galleryId: String, index: Int, image: SourceImage): Path = withContext(Dispatchers.IO) {
        val target = pageFile(galleryId, index)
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
                return HitomiHttp.bytes(url, image.headers)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                last = e
                AppLog.w(TAG, "download $url failed: ${e.message}", e)
            }
        }
        throw last ?: IOException("hitomi 图片地址为空")
    }

    // 封面：一页 25 张，8MB 够放几十页；滚回去不会重新下载
    private val coverCache = object : LruCache<String, ByteArray>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }

    fun cachedCover(url: String): ByteArray? = coverCache.get(url)

    /** 封面字节：命中内存缓存直接给；否则带 Referer 下载。 */
    suspend fun cover(image: SourceImage): ByteArray {
        val url = image.primaryUrl
        coverCache.get(url)?.let { return it }
        val bytes = HitomiHttp.bytes(url, image.headers)
        coverCache.put(url, bytes)
        return bytes
    }
}
