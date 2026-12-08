package com.hippo.ehviewer.picacg

import com.ehviewer.core.download.ChapterPlan
import com.ehviewer.core.download.DownloadPage
import com.ehviewer.core.download.DownloadPlan
import com.ehviewer.core.download.SourceDownloader
import com.ehviewer.core.download.extensionFromUrl
import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceImage
import com.ehviewer.core.source.picacg.PicacgSource
import com.hippo.ehviewer.download.source.DownloadHttpException
import com.hippo.ehviewer.download.source.SourceDownloaders
import com.hippo.ehviewer.util.AppLog

/**
 * 一章要下的页 + 落盘用目录名。
 *
 * [id] 就是 `SourceChapter.id`（picacg 是 order 的字符串形式），阅读器和进度都按它对上，
 * **不要**用标题当 key——标题能改，id 不能。
 */
data class PicacgChapterPlan(
    /** 1-based，等于 `SourceChapter.id`。 */
    val order: Int,
    val id: String,
    val title: String,
    /** `<两位序>-<清洗后的标题>`，如 `01-第 1 话 前編`。 */
    val dirName: String,
    val pages: List<SourceImage>,
)

/** 取页时整章失败、被跳过的那一话。不静默丢，任务结束后要能告诉用户「缺哪几话」。 */
data class PicacgSkippedChapter(
    val order: Int,
    val title: String,
    val reason: String,
)

/**
 * 一本的下载计划：章节 + 每章页表。
 *
 * [gid] 先留 Long：`DOWNLOADS` / `DownloadInfo` 现在都是 `(SITE, GID: Long)`。
 * **picacg 的 id 是 24 位十六进制，装不进 Long**——这里单列 [galleryId] 保住真实 id，
 * 落库方案（`DOWNLOADS` 加一列 `GID_TEXT`，占 v27）等码匠拍板再定，详见 docs/PICACG.md §11。
 */
data class PicacgDownloadPlan(
    val galleryId: String,
    val title: String,
    val chapters: List<PicacgChapterPlan>,
    val skipped: List<PicacgSkippedChapter> = emptyList(),
) {
    val pageCount: Int get() = chapters.sumOf { it.pages.size }

    fun chapterOf(order: Int): PicacgChapterPlan? = chapters.firstOrNull { it.order == order }
}

/**
 * picacg 下载的**计划层**：一本一个任务，任务内按章节顺序把每话页表拉出来。
 *
 * 这一层只回答「要下哪些页、落到哪个目录」，落盘 / CBZ / 进度 / 断点都归 M1 的公共层
 * （`SourceDownloader` + `SpiderDen` + `CbzArchive`）。M1 合入后把 [plan] 的返回换成
 * `DownloadPlan` 即可，取页逻辑不用动。
 *
 * 为什么一本一任务：一话一任务会让下载页出现「一本 12 话 = 12 张卡」，多选、批量、导出全乱；
 * 章节目录就是任务内的分段，进度按「几/几话」显示。
 *
 * 取页顺序：先一次不带 chapter 的 `detail`（拿章节表 + 第 1 话页），再逐话 `detail(id, order)`；
 * 两次都传 `includeRelated = false`，不再多打每话那次 `/recommendation`。
 */
class PicacgDownloader(
    /**
     * 这本已经**下完整**的话 id 集合。
     *
     * 默认查本地下载目录；单测注入假实现，不碰真磁盘。
     * 只有「整话页面全在」才算完成——下一页就算，续传仍要走 plan 拿页表。
     *
     * 参数放在 [source] 前面是为了让 `PicacgDownloader { source(...) }` 这种尾随 lambda
     * 仍然绑到 source（老调用点不用改）。
     */
    private val completedChapters: suspend (galleryId: String) -> Set<String> = {
        runCatching { PicacgDownloads.completedChapters(it) }.getOrDefault(emptySet())
    },
    private val source: () -> PicacgSource = { PicacgRepository.source() },
) : SourceDownloader {

    /**
     * M1 公共层要的形状：`DownloadPlan{chapters}`。
     *
     * 多话本按阅读顺序返回每一话，`dirName` 是 `01-标题` 这种子目录名；
     * 取页失败被跳过的话**不塞进 chapters**（runner 把空页当「没有」处理），
     * 缺哪几话在 [loadPlan] 的 `skipped` 里，由 UI 侧展示。
     */
    override suspend fun plan(galleryId: String, chapter: String?): DownloadPlan {
        val full = loadPlan(galleryId)
        // runner 只传 null（它不知道用户点了哪一话），一次性选择从 [PicacgChapterRequest] 取
        val requested = chapter?.takeIf { it.isNotBlank() } ?: PicacgChapterRequest.get(galleryId)
        val candidates = if (requested == null) {
            full.chapters
        } else {
            val wanted = full.chapters.filter { it.id == requested }
            if (wanted.isEmpty()) {
                throw SourceException.Parse(
                    "哔咔没有第 $requested 话（可下的是 ${full.chapters.joinToString { it.id }}）",
                )
            }
            wanted
        }
        // 已经整话下完的直接跳过：整本重复点不会重下一遍，单话重复点就是空计划（runner 会当完成结算）
        val done = completedChapters(galleryId)
        val selected = candidates.filterNot { it.id in done }
        // 续传口径：整本下载时，被剔掉的话算「已完成页数」，分母也按整本给。
        // 不给的话，暂停继续后计划只剩剩下那几话，进度会从 18/24 变成 6/12。
        // 「只下某一话」那类请求不算整本（分母就是那一话，和以前一致）。
        val wholeBook = requested == null
        val donePages = if (wholeBook) candidates.filter { it.id in done }.sumOf { it.pages.size } else 0
        return DownloadPlan(
            chapters = selected.map { planned ->
                ChapterPlan(
                    // picacg 的章节 id 就是 order，阅读器/进度都按它对上
                    id = planned.id,
                    title = planned.title,
                    dirName = planned.dirName,
                    pages = planned.pages.map { image ->
                        DownloadPage(
                            url = image.primaryUrl,
                            headers = image.headers,
                            ext = extensionFromUrl(image.primaryUrl),
                        )
                    },
                )
            },
            bookTotalPages = if (wholeBook) full.pageCount else 0,
            bookDonePages = donePages,
        )
    }

    /**
     * 直链过期（401/403）的判据：复用阅读器那套 `PicacgImagePolicy.isTokenExpired`。
     *
     * 不在这里再写一遍「只认 401/403」：两边岔开就会出现「阅读器能自愈、下载不能」。
     */
    override fun isExpiredLink(failure: Throwable): Boolean = failure is DownloadHttpException && PicacgImagePolicy.isTokenExpired(failure.status)

    /**
     * 回详情重取**这一话**的页表（只重取这一话，不是整本）。
     *
     * 下载一本 24 页要几分钟，中间令牌过期几乎必然发生；每页都重新拉一次详情太贵，
     * 所以 runner 按「话」缓存：同一话第一页过期时刷新，后面几页直接用新直链。
     */
    override suspend fun refreshChapter(galleryId: String, chapterId: String?): List<DownloadPage>? = runCatching {
        val detail = source().detail(galleryId, chapterId ?: "1", includeRelated = false)
        detail.pages.map { image ->
            DownloadPage(
                url = image.primaryUrl,
                headers = image.headers,
                ext = extensionFromUrl(image.primaryUrl),
            )
        }.takeIf { it.isNotEmpty() }
    }.onFailure {
        AppLog.w("PicacgDownload", "refresh chapter $galleryId/${chapterId ?: "1"} failed", it)
    }.getOrNull()

    /** 放进注册表；`EhApplication.onCreate` 调一次。 */
    fun install() {
        SourceDownloaders.register(SiteKey.PICACG, this)
        // 分话下载时 runner 的 total 只是那一话，整本页数由源自己按本地清单算
        SourceDownloaders.registerPageTotal(SiteKey.PICACG) { galleryId ->
            runCatching { PicacgDownloads.bookPageTotal(galleryId) }.getOrDefault(0)
        }
    }

    /**
     * 拉一本的计划。整本一页都取不到时抛 [SourceException]；
     * 单章失败只记进 [PicacgDownloadPlan.skipped]，不让整本失败。
     */
    suspend fun loadPlan(galleryId: String): PicacgDownloadPlan {
        val src = source()
        val first = src.detail(galleryId, includeRelated = false)
        val galleryTitle = first.gallery.title

        // 没有章节表：当单话本，第 1 话就是整本
        if (first.chapters.isEmpty()) {
            val dirName = picacgChapterDirName(1, galleryTitle)
            return PicacgDownloadPlan(
                galleryId = galleryId,
                title = galleryTitle,
                chapters = listOf(
                    PicacgChapterPlan(
                        order = 1,
                        id = "1",
                        title = galleryTitle,
                        dirName = dirName,
                        pages = first.pages,
                    ),
                ),
            )
        }

        val planned = mutableListOf<PicacgChapterPlan>()
        val skipped = mutableListOf<PicacgSkippedChapter>()

        for (chapter in first.chapters) {
            val order = chapterOrderOf(chapter.id, chapter.index)
            val title = chapter.title.ifBlank { "第 $order 话" }
            // 第 1 话的页上面那次 detail 已经带回来了，别再打一遍
            val pages = if (order == 1) {
                first.pages
            } else {
                runCatching { src.detail(galleryId, chapter.id, includeRelated = false).pages }
                    .getOrElse { error ->
                        skipped += PicacgSkippedChapter(order, title, picacgErrorText(error))
                        continue
                    }
            }
            if (pages.isEmpty()) {
                skipped += PicacgSkippedChapter(order, title, "这一话没有取到页（可能是审核中）")
                continue
            }
            planned += PicacgChapterPlan(
                order = order,
                id = chapter.id,
                title = title,
                dirName = picacgChapterDirName(order, title),
                pages = pages,
            )
        }

        if (planned.isEmpty()) {
            val firstSkipped = skipped.firstOrNull()
            throw SourceException.Parse(
                if (firstSkipped != null) {
                    "哔咔这本书一页都没取到：${firstSkipped.reason}"
                } else {
                    "哔咔这本书没有可下载的页"
                },
            )
        }
        return PicacgDownloadPlan(
            galleryId = galleryId,
            title = galleryTitle,
            chapters = planned,
            skipped = skipped,
        )
    }

    /** `SourceChapter.id` 是 1..n 的字符串；实在解析不出来的用 index+1 兜底。 */
    private fun chapterOrderOf(id: String, index: Int): Int = id.trim().toIntOrNull()?.takeIf { it > 0 } ?: (index + 1)
}

/**
 * 章节目录名：`01-第 1 话 前編`。
 *
 * 两位补零是为了**字符串排序等于阅读顺序**（10 话以上不会出现 `10-` 排在 `2-` 前面）。
 * 文件名里的非法字符换成 `_`，长度截到 60（中文按字符算，不是字节），
 * 截断后可能撞名——撞的是「序-标题」整体，序号不同就不会撞。
 */
fun picacgChapterDirName(order: Int, title: String): String {
    val safe = title
        .replace(Regex("""\s+"""), " ") // 制表符/换行当分隔符，别变成下划线
        .replace(Regex("""[\\/:*?"<>|]"""), "_")
        .replace(Regex("""[\u0000-\u001F\u007F]"""), "_")
        .trim()
        .trimEnd('.')
        .take(60)
        .trim()
        .ifBlank { "未命名" }
    return "%02d-%s".format(order, safe)
}
