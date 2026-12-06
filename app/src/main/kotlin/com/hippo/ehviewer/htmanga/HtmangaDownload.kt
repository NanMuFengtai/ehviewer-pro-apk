package com.hippo.ehviewer.htmanga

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
 * 绅士漫画（wnacg）的下载取页器。
 *
 * 和 hitomi 的区别只有一个：图片 URL 带按天有效的 `verify` 签名，所以**页表每次任务开始时
 * 现拉**（[HtmangaPageLoader] 也这么干）。跨天续传时 `SourceDownloadRunner` 会在失败后
 * 重拉一次页表换签名，URL 绝不落库。
 */
object HtmangaDownloader : SourceDownloader {
    override suspend fun plan(galleryId: String, chapter: String?): DownloadPlan {
        val gid = galleryId.toLongOrNull() ?: error("wnacg aid 应该是数字：$galleryId")
        val detail = HtmangaRepository.detail(gid.toString())
        val pages = detail.pages.map { image ->
            DownloadPage(
                url = image.primaryUrl,
                headers = image.headers,
                ext = HtmangaImages.extensionOf(image.primaryUrl),
            )
        }
        // wnacg 也没有多话：一个 chapter，目录直接用书名
        return DownloadPlan(listOf(ChapterPlan(title = detail.gallery.title, pages = pages)))
    }

    fun install() {
        SourceDownloaders.register(SiteKey.HTMANGA, this)
    }
}

/** 绅士漫画已下载页的落点：`downloadLocation/<gid-标题>/00000001.<ext>`。 */
object HtmangaDownloads {
    private const val SITE = SiteKey.HTMANGA

    suspend fun warm(galleryId: String) {
        val gid = galleryId.toLongOrNull() ?: return
        DownloadDirs.warm(SITE, gid)
    }

    /** 这一页下过的文件（扩展名按 URL 推，和下载时一致）。 */
    fun localPage(galleryId: String, index: Int, url: String): Path? {
        val gid = galleryId.toLongOrNull() ?: return null
        val name = perFilename(index, HtmangaImages.extensionOf(url))
        return DownloadDirs.localFile(SITE, gid, name)
    }

    /** 下载目录里的页表清单（断网也能进阅读器）。 */
    suspend fun manifest(galleryId: String): DownloadManifest? {
        val gid = galleryId.toLongOrNull() ?: return null
        val dir = DownloadDirs.warm(SITE, gid) ?: return null
        return DownloadManifests.read(dir)
    }

    suspend fun downloadDir(galleryId: String): Path? {
        val gid = galleryId.toLongOrNull() ?: return null
        return DownloadDirs.warm(SITE, gid)?.apply { mkdirs() }
    }
}
