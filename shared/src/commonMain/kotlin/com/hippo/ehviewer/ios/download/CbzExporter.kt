package com.hippo.ehviewer.ios.download

import com.ehviewer.core.download.DEFAULT_DOWNLOAD_EXT
import com.ehviewer.core.download.extensionFromUrl
import com.ehviewer.core.download.normalizeExtension
import com.ehviewer.core.source.SourceId
import com.hippo.ehviewer.ios.net.IosLog
import com.hippo.ehviewer.ios.source.CoreSources
import com.hippo.ehviewer.ios.source.Site
import okio.FileSystem

/**
 * CBZ 导出（对齐 Android 的 `CbzArchive` + `SourceDownloadRunner.archive()`）。
 *
 * 规则和 Android 一致：
 * - 条目顺序：页（`%08d.<ext>`）在前，`ComicInfo.xml` **最后一条**；
 * - 全部 **STORED**（不压缩），每条 `size > 0`；
 * - 文件名 `<gid>.cbz`，**落在各自的下载目录里**（单话是书名目录，多话是每话的子目录一个包，不另建布局）；
 * - 先写 `.part` 再原子改名，写完**读回校验**条目数 = 页数 + 1、顺序、method。
 *
 * 和 Android 的差别：Android 用 JNI 的 zip writer 直接 FD 追加；iOS 没有 `java.util.zip`，
 * 用 [StoredZip] 自己写（CRC32 自算，结果和 zlib 一致）。
 */
object CbzExporter {

    data class FileResult(
        val path: String,
        val bytes: Long,
        val pages: Int,
        /** 读回校验时拿到的条目名（页 + ComicInfo.xml），按顺序。 */
        val entries: List<String>,
    )

    data class Result(val files: List<FileResult>) {
        val totalBytes: Long get() = files.sumOf { it.bytes }
        val totalPages: Int get() = files.sumOf { it.pages }
        val ok: Boolean get() = files.isNotEmpty()
    }

    /**
     * 把一本已下载的书打成 CBZ；每话一个包，落在该话目录里。
     *
     * 元数据尽力而为：能从 core 拉到详情就补作者/标签/语言，拉不到（离线）就只写书名、页数、站点链接。
     */
    suspend fun export(site: Site, galleryId: String, sourceId: SourceId?): Result {
        val chapters = DownloadStore.chapters(site, galleryId)
        require(chapters.isNotEmpty()) { "这本没有下载目录或 pages.json" }

        // 元数据：离线时拿不到就退化成最小字段，绝不能因为补元数据失败就不导出
        val detail = sourceId?.let { id ->
            runCatching { CoreSources.detail(id, galleryId) }.getOrNull()
        }
        val artists = detail?.artists.orEmpty()
        val tags = detail?.gallery?.tags?.map { it.name }.orEmpty()
        val language = detail?.gallery?.language
        val web = when (site) {
            Site.HITOMI -> "https://hitomi.la/galleries/$galleryId.html"
            Site.HTMANGA -> "https://www.wnacg.com/photos-index-aid-$galleryId.html"
            else -> null
        }

        val results = ArrayList<FileResult>(chapters.size)
        for (chapter in chapters) {
            val manifest = chapter.manifest
            val pages = manifest.pages
            require(pages.isNotEmpty()) { "空清单：${chapter.dir.name}" }

            val inputs = ArrayList<StoredZip.Input>(pages.size + 1)
            for ((index, page) in pages.withIndex()) {
                val ext = normalizeExtension(page.ext) ?: extensionFromUrl(page.url) ?: DEFAULT_DOWNLOAD_EXT
                val file = chapter.dir / DownloadLayout.pageName(index, ext)
                val bytes = FileSystem.SYSTEM.read(file) { readByteArray() }
                require(bytes.isNotEmpty()) { "空页文件：$file" }
                inputs += StoredZip.Input(DownloadLayout.pageName(index, ext), bytes)
            }
            inputs += StoredZip.Input(
                CBZ_COMIC_INFO,
                ComicInfoXml.build(
                    title = manifest.title.ifBlank { DownloadStore.titleOf(site, galleryId) },
                    pageCount = pages.size,
                    web = web,
                    artists = artists,
                    tags = tags,
                    language = language,
                ).encodeToByteArray(),
            )

            val name = "${manifest.galleryId.ifBlank { galleryId }}.cbz"
            val target = chapter.dir / name
            val bytes = StoredZip.writeTo(target.toString(), inputs)

            // 读回校验：条目数、顺序、STORED、最后一条是 ComicInfo.xml
            val entries = StoredZip.readEntries(target.toString())
            check(entries.size == pages.size + 1) {
                "CBZ 条目数不对：${entries.size} != ${pages.size + 1}（$name）"
            }
            check(entries.last().name == CBZ_COMIC_INFO) { "CBZ 最后一条不是 $CBZ_COMIC_INFO（$name）" }
            check(entries.all { it.method == 0 && it.size > 0 }) { "CBZ 里有非 STORED 或空条目（$name）" }
            pages.indices.forEach { index ->
                val ext = normalizeExtension(pages[index].ext)
                    ?: extensionFromUrl(pages[index].url)
                    ?: DEFAULT_DOWNLOAD_EXT
                check(entries[index].name == DownloadLayout.pageName(index, ext)) {
                    "CBZ 第 ${index + 1} 条名字不对（$name）"
                }
            }
            IosLog.append("[cbz] wrote $name ${bytes}B pages=${pages.size} dir=${chapter.dir.name}")

            results += FileResult(
                path = target.toString(),
                bytes = bytes,
                pages = pages.size,
                entries = entries.map { it.name },
            )
        }
        return Result(results)
    }

    const val CBZ_COMIC_INFO = "ComicInfo.xml"
}

/** 便捷：把导出结果的第一份文件转成可分享的路径。 */
fun CbzExporter.Result.firstPath(): String? = files.firstOrNull()?.path
