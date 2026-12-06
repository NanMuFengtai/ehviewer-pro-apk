package com.hippo.ehviewer.hitomi

import com.ehviewer.core.files.mkdirs
import com.ehviewer.core.model.SiteKey
import com.hippo.ehviewer.download.source.ChapterPlan
import com.hippo.ehviewer.download.source.DownloadDirs
import com.hippo.ehviewer.download.source.DownloadManifest
import com.hippo.ehviewer.download.source.DownloadManifests
import com.hippo.ehviewer.download.source.DownloadPage
import com.hippo.ehviewer.download.source.DownloadPlan
import com.hippo.ehviewer.download.source.SourceDownloader
import com.hippo.ehviewer.download.source.SourceDownloaders
import com.hippo.ehviewer.spider.perFilename
import okio.Path

/**
 * hitomi 的下载取页器。
 *
 * 页表一次拿全（详情里就带着整本的 `SourceImage`，含 Referer 头），所以这里只是
 * 把 `SourceImage` 转成 [DownloadPage]。落盘、断点、CBZ 在 `SourceDownloadRunner`；
 * 阅读器读本地文件走 [HitomiDownloads.localPage]。
 */
object HitomiDownloader : SourceDownloader {
    override suspend fun plan(galleryId: String, chapter: String?): DownloadPlan {
        val gid = galleryId.toLongOrNull() ?: error("hitomi id 应该是数字：$galleryId")
        val detail = HitomiRepository.detail(gid.toString())
        val pages = detail.pages.map { image ->
            DownloadPage(url = image.primaryUrl, headers = image.headers, ext = "webp")
        }
        // hitomi 没有多话概念：一个 chapter，目录直接用书名
        return DownloadPlan(listOf(ChapterPlan(title = detail.gallery.title, pages = pages)))
    }

    /** 放进注册表；`EhApplication.onCreate` 调一次。 */
    fun install() {
        SourceDownloaders.register(SiteKey.HITOMI, this)
    }
}

/** hitomi 已下载页的落点：`downloadLocation/<gid-标题>/00000001.webp`。 */
object HitomiDownloads {
    private const val EXT = "webp"
    private const val SITE = SiteKey.HITOMI

    fun fileName(index: Int): String = perFilename(index, EXT)

    /** 预热下载目录（进阅读器时调一次，之后 [localPage] 不用再查库）。 */
    suspend fun warm(galleryId: String) {
        val gid = galleryId.toLongOrNull() ?: return
        DownloadDirs.warm(SITE, gid)
    }

    /** 这一页已经下载过就返回下载目录里的文件。 */
    fun localPage(galleryId: String, index: Int): Path? {
        val gid = galleryId.toLongOrNull() ?: return null
        return DownloadDirs.localFile(SITE, gid, fileName(index))
    }

    /** 下载目录里的页表清单（断网也能进阅读器）。 */
    suspend fun manifest(galleryId: String): DownloadManifest? {
        val gid = galleryId.toLongOrNull() ?: return null
        val dir = DownloadDirs.warm(SITE, gid) ?: return null
        return DownloadManifests.read(dir)
    }

    /** 下载目录（顺带建出来），给下载任务用。 */
    suspend fun downloadDir(galleryId: String): Path? {
        val gid = galleryId.toLongOrNull() ?: return null
        return DownloadDirs.warm(SITE, gid)?.apply { mkdirs() }
    }
}
