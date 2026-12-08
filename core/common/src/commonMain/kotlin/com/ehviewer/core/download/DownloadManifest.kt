package com.ehviewer.core.download

import com.ehviewer.core.download.DEFAULT_DOWNLOAD_EXT
import com.ehviewer.core.download.extensionFromUrl
import com.ehviewer.core.download.normalizeExtension
import com.ehviewer.core.files.delete
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.list
import com.ehviewer.core.files.read
import com.ehviewer.core.files.write
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.SourceImage
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.Path

/** 下载目录里记一份页表，离线打开阅读器时不用联网。 */
@Serializable
data class DownloadManifest(
    /** 清单格式版本；字段语义变了就加一，读不认识的版本就当没有清单。 */
    val version: Int = DownloadManifests.CURRENT_VERSION,
    val site: String,
    /** 站点自己的作品 id（picacg 是 24 位十六进制），统一用字符串。 */
    val galleryId: String,
    val title: String,
    /**
     * 多话源这一话的 id（picacg 的 `"1".."n"`）；单话源为 null。
     *
     * v1 的可选字段：老文件没有就是 null，阅读器按目录名前缀兜底。
     */
    val chapterId: String? = null,
    val pages: List<ManifestPage>,
    /** 写这份清单的时间；htmanga 的 URL 按天有效，超过一天就别当网络地址用了。 */
    val savedAt: Long = 0,
)

@Serializable
data class ManifestPage(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val ext: String? = null,
    /**
     * 落盘字节数（v1 可选字段）。
     *
     * 老清单没有这个字段：读的时候 null 就跳过校验，行为与以前一致。
     * 有它之后，截断的 jpg 不能再被「宽容解码」成灰图当成成功——大小对不上就回网络/出错误页。
     */
    val bytes: Long? = null,
)

/**
 * 页文件名：`%08d.<ext>`，页号从 1 开始，和下载落盘、CBZ 条目名同一套规则。
 *
 * 不用 `String.format`：那是 JVM 专有 API，commonMain 编到 K/N（iOS）时会直接
 * `Unresolved reference 'format'`。`padStart` 是 stdlib，两端都能编。
 */
fun manifestPageFileName(index: Int, extension: String = ""): String = (index + 1).toString().padStart(8, '0') + "." + extension

/**
 * 页表清单的读写。
 *
 * 为什么要有它：阅读器进一本要先拿到「第 1..N 页分别是什么」，这一步原来是联网的，
 * 结果下载完一到离线就打开失败。清单放在下载目录里（`pages.json`），阅读器优先读它；
 * 里面的 URL 可能过期，但**本地文件都在**，只有缺页时才回网络。
 */
object DownloadManifests {
    const val FILE_NAME = "pages.json"

    /** 当前清单版本，写进 `version` 字段；iOS 以后按同一个 schema 读写。 */
    const val CURRENT_VERSION = 1

    // encodeDefaults：version / savedAt 有默认值，不打开就不会写进文件，iOS 那边会读不到
    // explicitNulls = false：chapterId / bytes 为空时**省略键**，和两端历史上的文件字节级一致
    // （开着它会写 `"chapterId":null`，读端都吃，但 diff 出来是「每本都多一行 null」，没必要）
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    /** 序列化成写进 `pages.json` 的那段文本；单测拿它跟历史文件逐字节比。 */
    internal fun encodeToString(manifest: DownloadManifest): String = json.encodeToString(DownloadManifest.serializer(), manifest)

    fun write(dir: Path, manifest: DownloadManifest) {
        runCatching {
            val bytes = encodeToString(manifest).encodeToByteArray()
            (dir / FILE_NAME).write { write(bytes) }
        }
    }

    fun read(dir: Path): DownloadManifest? = runCatching {
        val file = dir / FILE_NAME
        if (!file.exists()) return null
        val text = file.read { readByteArray().decodeToString() }
        parse(text)
    }.getOrNull()

    /** 解析清单文本；版本不认识返回 null（宁可回网络，也不要拿旧字段解释新文件）。 */
    fun parse(text: String): DownloadManifest? = runCatching {
        val manifest = json.decodeFromString(DownloadManifest.serializer(), text)
        manifest.takeIf { it.version == CURRENT_VERSION }
    }.getOrNull()

    fun delete(dir: Path) {
        (dir / FILE_NAME).takeIf { it.exists() }?.delete()
    }

    /** 目录里是不是已经有这套页的完整文件（清单页数对得上且文件都在）。 */
    fun isComplete(dir: Path, manifest: DownloadManifest): Boolean {
        if (manifest.pages.isEmpty()) return false
        val names = dir.list().map { it.name }.toSet()
        return manifest.pages.indices.all { index ->
            val page = manifest.pages[index]
            val ext = normalizeExtension(page.ext) ?: extensionFromUrl(page.url) ?: DEFAULT_DOWNLOAD_EXT
            manifestPageFileName(index, ext) in names
        }
    }
}

/** 把清单还原成「详情」，离线时阅读器就用它（页地址可能过期，但本地文件都在）。 */
fun DownloadManifest.toDetail(source: SourceId): SourceGalleryDetail = SourceGalleryDetail(
    gallery = SourceGallery(
        source = source,
        id = galleryId,
        title = title,
        pageCount = pages.size,
    ),
    pages = pages.map { page ->
        SourceImage(
            urls = listOf(page.url),
            headers = page.headers,
            mimeType = page.ext?.let { "image/$it" },
        )
    },
)
