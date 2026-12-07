package com.hippo.ehviewer.picacg

import com.ehviewer.core.database.model.DownloadInfo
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

/** 一话的本地状态：已下好几页 / 清单里几页。没下载过的话不出现在表里。 */
data class PicacgChapterDownload(val downloaded: Int, val total: Int) {
    val complete: Boolean get() = total > 0 && downloaded >= total
}

/**
 * 「盘上实际页数」和「下载记录里写的页数」不一致时怎么办（纯函数，单测锁住）。
 *
 * 起因是个真 bug：下完两话卡片写 24P，删掉一话后盘上只剩 12 页，卡片还是 24P。
 * 页数写在 `DOWNLOADS` 里，改它要走 `DownloadManager` 那条「改 info.pages → 写库 →
 * notifyFlow」的链路；那条链路在主线程上会失败，而调用方包了 `runCatching`，
 * 于是**不报错、也不刷新**。所以判据单独抽出来，写回失败时至少能靠日志看出来。
 *
 * 注意 [SkipRunning]：任务在跑时不能动页数，否则进度条的分母会跟着跳。
 */
enum class PicacgPageTotalAction {
    /** 盘上和库里一致，什么都不用做。 */
    Keep,

    /** 盘上还有页：把页数写回下载记录（卡片跟着 notifyFlow 刷新）。 */
    WriteBack,

    /** 盘上一话不剩：整条下载记录撤掉。 */
    DropRecord,

    /** 任务正在下载/排队，页数归 runner 管，别插手。 */
    SkipRunning,
}

/**
 * @param leftChapters 盘上还剩几话（按话目录数，不是按页）
 * @param diskPages 盘上还剩几页（各话清单页数之和）
 * @param dbPages 下载记录里现在写的页数
 * @param running 这一本是不是正在下载/排队
 */
fun picacgPageTotalAction(leftChapters: Int, diskPages: Int, dbPages: Int, running: Boolean): PicacgPageTotalAction = when {
    running -> PicacgPageTotalAction.SkipRunning
    leftChapters <= 0 -> PicacgPageTotalAction.DropRecord
    // 话目录还在但页数记成 0：清单坏了，别把卡片改成 0P，留着让人看到异常
    diskPages <= 0 -> PicacgPageTotalAction.Keep
    diskPages == dbPages -> PicacgPageTotalAction.Keep
    else -> PicacgPageTotalAction.WriteBack
}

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
        // 老清单没有字节数：能读到文件大小的补一次（每台设备每个目录一次）
        withContext(Dispatchers.IO) { store.ensureBytesBackfilled() }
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
    suspend fun localPageCount(galleryId: String, chapter: String): Int = withContext(Dispatchers.IO) {
        // 定位目录要先查库（DownloadDirs 懒加载），一起放进 IO
        val store = store(galleryId) ?: return@withContext 0
        store.completePages(chapter)
    }

    /** 这一话的清单里记了几页（本地清单口径，和站点当前页数可能不同）。 */
    suspend fun chapterTotalPages(galleryId: String, chapter: String): Int = withContext(Dispatchers.IO) {
        // 定位目录要查库（DownloadDirs 懒加载），这一步也得在 IO 上：详情页每话都会调
        val store = store(galleryId) ?: return@withContext 0
        runCatching { store.find(chapter)?.manifest?.pages?.size ?: 0 }.getOrDefault(0)
    }

    /**
     * 各话「已下 / 共几页」，一次读完一本。
     *
     * 详情页的章节行用它。整段在 IO 上做：以前的写法在 `viewModelScope`（主线程）里
     * 逐话调 [chapterTotalPages] 和 [localPageCount]，两个函数开头都先 `store(...)` 查库，
     * 主线程读盘/读库的 StrictMode 红字就是这么来的。
     * 没下载过（清单一页都没有）的话不进表，界面据此显示「下载」而不是「已下载 0 页」。
     */
    suspend fun chapterPages(galleryId: String, chapters: List<String>): Map<String, PicacgChapterDownload> = withContext(Dispatchers.IO) {
        val store = store(galleryId) ?: return@withContext emptyMap()
        chapters.mapNotNull { id ->
            val local = runCatching { store.find(id) }.getOrNull() ?: return@mapNotNull null
            val total = local.manifest.pages.size
            if (total <= 0) return@mapNotNull null
            id to PicacgChapterDownload(
                downloaded = runCatching { store.completePages(local) }.getOrDefault(0),
                total = total,
            )
        }.toMap()
    }

    /**
     * 用**盘上实际页数**校正下载记录里的「xP」，返回校正后的页数。
     *
     * 起因是个真 bug：两话下完卡片写 24P，删掉一话盘上只剩 12 页，卡片还写 24P。
     * 只走「删话时顺手刷一次」不够——删目录失败、进程被杀、外部存储里的文件被别的
     * 程序清掉，都会让记录和盘上对不上。所以这里把判断做成可重入的：谁调都行，
     * 一致就什么都不做。
     *
     * 查找下载记录**先按 `gidText` 精确匹配**，再退回 `gid`：`gidText` 是完整 24 位
     * 十六进制，`gid` 是 60 bit 前缀，从不同入口（列表/收藏/下载页）拿到的 id 形态
     * 不完全一样，只按 gid 查会静默落空。
     */
    suspend fun syncPageTotal(galleryId: String): Int = withContext(Dispatchers.IO) {
        val gid = gidOf(galleryId) ?: return@withContext 0
        // 先看有没有下载记录：没下过这本的话连扫都不用扫（详情页每次刷新都会调到这里）
        val info = findDownloadRow(galleryId, gid) ?: return@withContext 0
        val disk = scanDisk(galleryId)
        val running = info.state == DownloadInfo.STATE_DOWNLOAD || info.state == DownloadInfo.STATE_WAIT
        val action = picacgPageTotalAction(disk.chapters, disk.pages, info.pages, running)
        when (action) {
            PicacgPageTotalAction.Keep -> Unit
            // 页数已经算出来了，直接写回，不再让源算一遍：那一步在源没注册时会返回 0，
            // 于是「什么都没发生」且没有任何报错——正是这个 bug 藏了两轮的原因
            PicacgPageTotalAction.WriteBack -> runCatching {
                DownloadManager.setPageTotal(SITE, info.gid, disk.pages)
            }.onFailure { AppLog.w(TAG, "syncPageTotal $galleryId: write back failed", it) }
            PicacgPageTotalAction.DropRecord -> runCatching {
                DownloadManager.deleteDownload(SITE, info.gid, deleteFiles = true)
            }.onFailure { AppLog.w(TAG, "syncPageTotal $galleryId: drop record failed", it) }
            PicacgPageTotalAction.SkipRunning -> Unit
            // 同一个 when 覆盖所有分支，新增动作时编译器会提醒
        }
        AppLog.i(
            TAG,
            "syncPageTotal $galleryId gid=$gid chapters=${disk.chapters} diskPages=${disk.pages} dbPages=${info.pages} action=$action",
        )
        disk.pages
    }

    /** 盘上一共有几话、几页（扫一次，别按话反复扫）。 */
    private suspend fun scanDisk(galleryId: String): DiskBook = withContext(Dispatchers.IO) {
        val store = store(galleryId) ?: return@withContext DiskBook(0, 0)
        val chapters = runCatching { store.chapters() }.onFailure {
            AppLog.w(TAG, "scanDisk $galleryId: scan failed", it)
        }.getOrDefault(emptyList())
        DiskBook(chapters = chapters.size, pages = chapters.sumOf { it.manifest.pages.size })
    }

    private fun findDownloadRow(galleryId: String, gid: Long): DownloadInfo? = DownloadManager.downloadInfoList.firstOrNull { it.site == SITE && it.gidText == galleryId }
        ?: DownloadManager.getDownloadInfo(SITE, gid)

    private data class DiskBook(val chapters: Int, val pages: Int)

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
    suspend fun deleteChapter(galleryId: String, chapter: String): Int = withContext(Dispatchers.IO) {
        val store = store(galleryId) ?: return@withContext 0
        val target = runCatching { store.find(chapter) }.getOrNull()
        if (target == null) {
            AppLog.w(TAG, "deleteChapter $galleryId/$chapter: 盘上没有这一话，什么都没删")
            return@withContext runCatching { store.chapters().size }.getOrDefault(0)
        }
        runCatching { target.dir.delete() }.onFailure {
            AppLog.w(TAG, "deleteChapter $galleryId/$chapter: delete failed", it)
        }
        // 剩下几话按**删完之后重扫**的结果算，不按删之前减一：外部存储偶尔删不掉，
        // 那时话数没变，页数也就不该改
        val left = runCatching { store.chapters().size }.getOrDefault(0)
        when (picacgChapterDeleteOutcome(left)) {
            // 剩下的话：把盘上页数写回 + 刷新卡片（syncPageTotal 自己会再按盘上情况判一次）
            PicacgChapterDeleteOutcome.RefreshPageTotal -> syncPageTotal(galleryId)
            // 一话不剩：整条下载记录一起撤掉，留一条 0P 的空白下载比「没下过」更让人慌
            PicacgChapterDeleteOutcome.RemoveDownloadRecord -> gidOf(galleryId)?.let { gid ->
                runCatching { DownloadManager.deleteDownload(SITE, gid, deleteFiles = true) }
                    .onFailure { AppLog.w(TAG, "deleteChapter $galleryId: drop record failed", it) }
            }
        }
        AppLog.i(TAG, "deleteChapter $galleryId/$chapter: left=$left")
        left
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
