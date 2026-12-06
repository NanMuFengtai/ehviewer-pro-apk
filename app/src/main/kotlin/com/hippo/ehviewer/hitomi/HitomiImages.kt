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
 * 阅读器只认最终文件。封面走「内存 LRU + 磁盘 24h」两层：
 * 之前只有内存，冷启动每次都要重下 25 张缩略图（代理 + 模拟器下首屏十几秒），
 * 现在第二次起直接读盘。
 */
object HitomiImages {
    private val root: Path = appCtx.cacheDir.toOkioPath() / "hitomi"

    /** 封面磁盘缓存有效期。 */
    private const val COVER_TTL_MS = 24 * 60 * 60 * 1000L

    fun pageFile(galleryId: String, index: Int): Path = root / galleryId / "${index + 1}.webp"

    fun localPage(galleryId: String, index: Int): Path? = pageFile(galleryId, index).takeIf { it.exists() }

    /**
     * 这一页的本地文件：下载目录优先，其次阅读缓存。
     *
     * 正式下载（`downloadLocation`）与阅读缓存（`cacheDir`）是两套目录，
     * 缓存随时可能被系统清掉，下载目录不会。阅读器只认这个函数，不关心文件在哪。
     */
    fun resolvePage(galleryId: String, index: Int): Path = HitomiDownloads.localPage(galleryId, index) ?: pageFile(galleryId, index)

    /** 拿一页的本地文件；没有就按 [image] 的 URL 和头下载。 */
    suspend fun ensure(galleryId: String, index: Int, image: SourceImage): Path = withContext(Dispatchers.IO) {
        // 已经正式下载过：直接把下载目录里的文件给阅读器，不再走网络
        HitomiDownloads.localPage(galleryId, index)?.let { return@withContext it }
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

    /** 封面盘上文件名：URL 最后一段就是 `{hash}.webp`，天然唯一。 */
    private fun coverName(url: String): String {
        val name = url.substringAfterLast('/').substringBefore('?')
        val safe = name.isNotEmpty() && name.length <= 128 && name.none { it == '/' || it == '\\' }
        return if (safe) name else "cover-" + url.hashCode().toUInt().toString(16)
    }

    private fun coverFile(url: String): File = File(root.toFile(), "covers/${coverName(url)}")

    fun cachedCover(url: String): ByteArray? = coverCache.get(url)

    /**
     * 封面字节：内存 → 磁盘（24h）→ 带 Referer 下载。
     *
     * hitomi 的缩略图必须带 `Referer: https://hitomi.la/`，所以不能交给 Coil 的网络层自己拉。
     */
    suspend fun cover(image: SourceImage): ByteArray = withContext(Dispatchers.IO) {
        val url = image.primaryUrl
        coverCache.get(url)?.let { return@withContext it }
        val file = coverFile(url)
        if (file.isFile && System.currentTimeMillis() - file.lastModified() <= COVER_TTL_MS) {
            val cached = runCatching { file.readBytes() }.getOrNull()
            if (cached != null && cached.isNotEmpty()) {
                coverCache.put(url, cached)
                return@withContext cached
            }
        }
        val bytes = download(image)
        coverCache.put(url, bytes)
        runCatching {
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
        }.onFailure { AppLog.w(TAG, "cover cache write failed: ${it.message}", it) }
        bytes
    }
}
