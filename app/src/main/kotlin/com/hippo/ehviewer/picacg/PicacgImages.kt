package com.hippo.ehviewer.picacg

import com.ehviewer.core.files.exists
import com.ehviewer.core.source.SourceImage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path
import okio.Path.Companion.toOkioPath
import splitties.init.appCtx

/**
 * picacg 的正文页缓存。
 *
 * 目录按「本子 + 话」分层：`cacheDir/picacg/<comicId>-<chapter>/<页号>.<ext>`，
 * 同一本不同话的页码不会互相覆盖（进度也要按 (gid, chapter) 记）。
 */
object PicacgImages {

    private val root: Path = appCtx.cacheDir.toOkioPath() / "picacg"

    fun extensionOf(url: String): String {
        val name = url.substringAfterLast('/').substringBefore('?')
        val ext = name.substringAfterLast('.', "")
        return ext.takeIf { it.lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif") } ?: "jpg"
    }

    fun pageFile(galleryId: String, chapter: String, index: Int, url: String): Path = root / "$galleryId-$chapter" / "${index + 1}.${extensionOf(url)}"

    fun localPage(galleryId: String, chapter: String, index: Int, url: String): Path? = pageFile(galleryId, chapter, index, url).takeIf { it.exists() }

    /** 只读缓存版的下载目录查找（openSource/save 不能挂起；进阅读器前已预热）。 */
    fun localDownloaded(galleryId: String, chapter: String, index: Int): Path? = PicacgDownloads.storeOrNull(galleryId)?.page(chapter, index)

    /** 下载目录优先（正式下载过），其次阅读缓存。阅读器只认这个。 */
    suspend fun resolvePage(galleryId: String, chapter: String, index: Int, url: String): Path = PicacgDownloads.localPage(galleryId, chapter, index) ?: pageFile(galleryId, chapter, index, url)

    /**
     * 取这一页的字节并落进阅读缓存。
     *
     * [refreshImage] 是「回详情重新取这一页直链」：picacg 的直链带时效令牌，
     * 过期后取图回 401/403，这里换新直链重放一次（见 [fetchPageBytesWithTokenRefresh]）。
     */
    suspend fun ensure(
        galleryId: String,
        chapter: String,
        index: Int,
        image: SourceImage,
        refreshImage: suspend () -> SourceImage? = { null },
    ): Path = withContext(Dispatchers.IO) {
        // 正式下载过：直接给下载目录里的文件，断网也能翻（签名/登录态都无所谓）
        PicacgDownloads.localPage(galleryId, chapter, index)?.let { return@withContext it }
        val cached = pageFile(galleryId, chapter, index, image.primaryUrl)
        if (cached.exists()) return@withContext cached

        val fetched = fetchPageBytesWithTokenRefresh(
            initial = image,
            refresh = refreshImage,
            fetch = { fetchBytes(it) },
        )
        // 刷新过直链的话，扩展名可能跟着变，按最终 URL 重算目标路径
        val target = pageFile(galleryId, chapter, index, fetched.image.primaryUrl)
        writeAtomically(target, fetched.bytes)
        target
    }

    /** 按 URL 取字节：走真实 OkHttp，401 时由上层刷新直链后重试。 */
    private suspend fun fetchBytes(image: SourceImage): ByteArray = PicacgHttp.bytes(image.primaryUrl, image.headers)

    /** 先写 `.part` 再 rename：中途被杀不会留半张图给阅读器。 */
    private fun writeAtomically(target: Path, bytes: ByteArray) {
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
    }

    /** 清掉某一话的缓存（强制刷新用）。 */
    fun clearChapter(galleryId: String, chapter: String) {
        val dir = (root / "$galleryId-$chapter").toFile()
        dir.listFiles()?.forEach { it.delete() }
        dir.delete()
    }
}
