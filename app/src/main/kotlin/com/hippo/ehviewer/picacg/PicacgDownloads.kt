package com.hippo.ehviewer.picacg

import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.SourceChapter
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.SourceImage
import com.ehviewer.core.source.picacg.PicacgId
import com.hippo.ehviewer.download.source.ChapterStore
import com.hippo.ehviewer.download.source.DownloadDirs
import com.hippo.ehviewer.util.AppLog
import okio.Path

private const val TAG = "PicacgDownloads"

/**
 * picacg 的**离线下载**读取口。
 *
 * 布局是 `<书名>/<话目录>/pages.json` + `%08d.<ext>`（见 docs/MULTI-SOURCE-DOWNLOAD.md §4.1）。
 * 阅读器/详情页在联网失败时用它兜底：只要那一话下过，断网也能翻页；没下过就返回 null，
 * 调用方继续走网络，**不会**拿别的话的页凑数。
 *
 * 这里只读不写：下载落盘归 `SourceDownloadRunner`（取页器是 `PicacgDownloader` 那层）。
 */
object PicacgDownloads {
    private const val SITE = SiteKey.PICACG

    /** 下载目录（预热 + 缓存），没有下载记录返回 null。 */
    suspend fun store(galleryId: String): ChapterStore? {
        val dir = dirOf(galleryId) ?: return null
        return ChapterStore(dir)
    }

    /** 只读缓存版：没预热过返回 null（给不能挂起的调用点）。 */
    fun storeOrNull(galleryId: String): ChapterStore? {
        val gid = gidOf(galleryId) ?: return null
        val dir = DownloadDirs.peek(SITE, gid) ?: return null
        return ChapterStore(dir)
    }

    /** 这一话第 [index] 页的本地文件；没下过返回 null。 */
    suspend fun localPage(galleryId: String, chapter: String, index: Int): Path? {
        val store = store(galleryId) ?: return null
        return store.page(chapter, index)
    }

    /**
     * 用本地文件拼一份详情（章节表也来自本地目录），断网时给阅读器和详情页用。
     *
     * [chapter] 为 null 时取第一话。一章都找不到返回 null。
     */
    suspend fun localDetail(galleryId: String, chapter: String?): SourceGalleryDetail? {
        val store = store(galleryId) ?: return null
        val chapters = runCatching { store.chapters() }.onFailure {
            AppLog.w(TAG, "localDetail $galleryId: scan failed", it)
        }.getOrDefault(emptyList())
        if (chapters.isEmpty()) return null
        val target = store.find(chapter) ?: return null
        val pages = target.manifest.pages.map { SourceImage(urls = listOf(it.url), headers = it.headers, mimeType = it.ext?.let { ext -> "image/$ext" }) }
        if (pages.isEmpty()) return null
        AppLog.i(TAG, "local detail $galleryId chapter=${target.id ?: chapter} pages=${pages.size}")
        return SourceGalleryDetail(
            gallery = SourceGallery(
                source = SourceId.PICACG,
                id = galleryId,
                title = target.manifest.title,
                pageCount = pages.size,
            ),
            pages = pages,
            chapters = chapters.mapIndexed { index, item ->
                SourceChapter(
                    id = item.id ?: (index + 1).toString(),
                    title = item.title,
                    index = index,
                    pageCount = item.manifest.pages.size,
                )
            },
            uploader = null,
        )
    }

    /** 这一话本地有几页（用于界面提示「已下载 x/y 页」）。 */
    suspend fun localPageCount(galleryId: String, chapter: String): Int = store(galleryId)?.completePages(chapter) ?: 0

    private suspend fun dirOf(galleryId: String): Path? {
        val gid = gidOf(galleryId) ?: return null
        return DownloadDirs.warm(SITE, gid)
    }

    /**
     * 完整 id（24 位十六进制）或 15 位 `GID` 前缀都认。
     *
     * 下载页拿到的条目 `GID_TEXT` 可能为空（历史行），阅读器就只能拿到数字 gid；
     * 两种输入都要能定位到同一个下载目录，否则「下载过却回退网络」。
     */
    private fun gidOf(galleryId: String): Long? = runCatching { PicacgId.toLongGid(galleryId) }.getOrNull()
        ?: galleryId.trim().toLongOrNull(16)
}
