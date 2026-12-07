package com.hippo.ehviewer.picacg

import com.ehviewer.core.files.exists
import com.ehviewer.core.source.SourceImage
import com.ehviewer.core.source.picacg.PicacgFake
import java.io.File
import java.io.IOException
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
 * 内测假数据（`fake-image://`）直接在本地生成 PNG，不联网。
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

    suspend fun ensure(galleryId: String, chapter: String, index: Int, image: SourceImage): Path = withContext(Dispatchers.IO) {
        // 正式下载过：直接给下载目录里的文件，断网也能翻（签名/登录态都无所谓）
        PicacgDownloads.localPage(galleryId, chapter, index)?.let { return@withContext it }
        val url = image.primaryUrl
        val target = pageFile(galleryId, chapter, index, url)
        if (target.exists()) return@withContext target
        val bytes = if (PicacgFake.isFakeImage(url)) {
            PicacgFakeImages.pagePng(url.removePrefix(PicacgFake.IMAGE_SCHEME))
        } else {
            PicacgHttp.bytes(url, image.headers)
        }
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

    /** 清掉某一话的缓存（强制刷新用）。 */
    fun clearChapter(galleryId: String, chapter: String) {
        val dir = (root / "$galleryId-$chapter").toFile()
        dir.listFiles()?.forEach { it.delete() }
        dir.delete()
    }
}

/** 图片下载失败时给个能读的提示，别把整页崩掉。 */
internal fun Throwable.imageErrorText(): String = message ?: IOException("图片加载失败").message.orEmpty()
