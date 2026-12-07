package com.hippo.ehviewer.picacg

import com.ehviewer.core.files.delete
import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.SourceChapter
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.SourceImage
import com.ehviewer.core.source.picacg.PicacgId
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.source.ChapterStore
import com.hippo.ehviewer.download.source.DownloadDirs
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path

private const val TAG = "PicacgDownloads"

/**
 * 删掉某一话之后的处置（纯函数，单测锁住）。
 *
 * - 还剩话：把整本已下页数写回并刷新卡片；
 * - 一话不剩：整条下载记录一起撤掉。
 *
 * 为什么不是「留一条 0P 的下载」：卡片点进去是空目录、阅读器也打不开，
 * 比「没下载过」更让人以为坏了。这条规则写死在这里，调用方只按结果执行。
 */
enum class PicacgChapterDeleteOutcome {
    RefreshPageTotal,
    RemoveDownloadRecord,
}

fun picacgChapterDeleteOutcome(leftChapters: Int): PicacgChapterDeleteOutcome = if (leftChapters <= 0) PicacgChapterDeleteOutcome.RemoveDownloadRecord else PicacgChapterDeleteOutcome.RefreshPageTotal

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

    /** 这一话的清单里记了几页（本地清单口径，和站点当前页数可能不同）。 */
    suspend fun chapterTotalPages(galleryId: String, chapter: String): Int {
        val store = store(galleryId) ?: return 0
        // 读清单要扫目录，不能在主线程做（详情页每话都会查一次，StrictMode 会报）
        return withContext(Dispatchers.IO) {
            runCatching { store.find(chapter)?.manifest?.pages?.size ?: 0 }.getOrDefault(0)
        }
    }

    /** 这一话是不是**整话下完**（每一页的文件都在）。半截的不算，免得续传被跳过。 */
    suspend fun isChapterComplete(galleryId: String, chapter: String): Boolean {
        val expected = chapterTotalPages(galleryId, chapter)
        if (expected <= 0) return false
        return localPageCount(galleryId, chapter) >= expected
    }

    /**
     * 整本**已下到本地**的总页数（各话清单里记的页数之和）。
     *
     * 下载页卡片的「xP」用它：分话下载时单次的 `total` 只是那一话，
     * 直接写回 `info.pages` 就会显示成「2 話 · 12P」——库里明明有 24 页。
     */
    suspend fun bookPageTotal(galleryId: String): Int = withContext(Dispatchers.IO) {
        val store = store(galleryId) ?: return@withContext 0
        runCatching { store.chapters().sumOf { it.manifest.pages.size } }.getOrDefault(0)
    }

    /** 已经整话下完的章节 id 集合（计划层据此跳过，不重复下）。 */
    suspend fun completedChapters(galleryId: String): Set<String> = withContext(Dispatchers.IO) {
        val store = store(galleryId) ?: return@withContext emptySet()
        val chapters = runCatching { store.chapters() }.onFailure {
            AppLog.w(TAG, "completedChapters $galleryId: scan failed", it)
        }.getOrDefault(emptyList())
        chapters.mapNotNull { local ->
            val id = local.id ?: return@mapNotNull null
            val expected = local.manifest.pages.size
            if (expected > 0 && store.completePages(id) >= expected) id else null
        }.toSet()
    }

    /**
     * 删掉某一话的本地文件，返回还剩几话。
     *
     * 一话都不剩时把下载页那条记录也撤掉——留着一条指向空目录的下载，点进去就是空白，
     * 比「没下载过」更让人困惑。删子集的情况退出码是剩下的话数，调用方据此刷新界面。
     */
    suspend fun deleteChapter(galleryId: String, chapter: String): Int {
        val store = store(galleryId) ?: return 0
        val target = runCatching { store.find(chapter) }.getOrNull() ?: return runCatching { store.chapters().size }.getOrDefault(0)
        runCatching { target.dir.delete() }.onFailure {
            AppLog.w(TAG, "deleteChapter $galleryId/$chapter: delete failed", it)
        }
        val left = runCatching { store.chapters().size }.getOrDefault(0)
        when (picacgChapterDeleteOutcome(left)) {
            // 剩下的话：页数写回库 + 刷新卡片，走 DownloadManager 现有的
            // 「改 info.pages → 持久化 → notifyFlow」那一条，不在这里另写一份库更新
            PicacgChapterDeleteOutcome.RefreshPageTotal -> gidOf(galleryId)?.let { gid ->
                runCatching { DownloadManager.refreshPageTotal(SITE, gid) }
                    .onFailure { AppLog.w(TAG, "deleteChapter $galleryId: refresh page total failed", it) }
            }
            PicacgChapterDeleteOutcome.RemoveDownloadRecord -> Unit
        }
        if (left == 0) {
            val gid = gidOf(galleryId)
            if (gid != null) {
                runCatching { DownloadManager.deleteDownload(SITE, gid, deleteFiles = true) }
                    .onFailure { AppLog.w(TAG, "deleteChapter $galleryId: drop download row failed", it) }
            }
        }
        AppLog.i(TAG, "deleteChapter $galleryId/$chapter: left=$left")
        return left
    }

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
