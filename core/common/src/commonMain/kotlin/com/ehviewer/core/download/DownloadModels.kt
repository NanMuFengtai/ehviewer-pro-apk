package com.ehviewer.core.download

/** 推不出扩展名时的兜底。 */
const val DEFAULT_DOWNLOAD_EXT: String = "jpg"

/** 扩展名合法长度上限，和 CBZ 校验（`\w{3,4}`）保持一致。 */
private const val MAX_EXT_LENGTH = 4

/**
 * 下载时的一页。
 *
 * 只描述「这一页怎么拿」，不关心站点：直链源（hitomi、绅士漫画）每页就是一个 URL
 * 加一组请求头；需要登录的源把鉴权头一起放进来即可。
 *
 * 放在 `core/common` 是为了 Android 与 iOS 共用同一份 `pages.json` 字段映射，
 * 两端不各写一套转换，清单 schema 不会漂。
 */
data class DownloadPage(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** 不带点；为空时按 URL 后缀推，再推不出来用 [DEFAULT_DOWNLOAD_EXT]。 */
    val ext: String? = null,
)

/**
 * 一个下载任务要下什么。
 *
 * 单话源（hitomi、绅士漫画、E 站）返回一个 `id = null` 的 [ChapterPlan]；
 * 多话源（picacg）按阅读顺序返回多话，runner 依次下、每话落一个子目录。
 *
 * [chapters] 只放**本次真的要去取**的话：多话本续传时，已经整话下完的话不会出现在这里
 * （取页计划由源自己剔除）。所以进度不能只看 [chapters] 求和，否则「两话下完一话再继续」
 * 的分母会从 24 变 12——用 [bookTotalPages] / [bookDonePages] 把整本口径补回来。
 */
data class DownloadPlan(
    val chapters: List<ChapterPlan>,
    /**
     * 整本页数（含 [chapters] 之外、已经下完的话）。0 表示「就是各话之和」。
     *
     * 进度的分母用它：暂停后继续只下剩下的话，分母仍然是整本，进度不会突然从 18/24 变成 6/12。
     */
    val bookTotalPages: Int = 0,
    /**
     * [chapters] 之外、盘上已经下完的页数（续传起点）。
     *
     * 用作显示页号的偏移：计划内第 0 页在整本里其实是第 [bookDonePages] 页。
     */
    val bookDonePages: Int = 0,
) {
    /** 整本页数：优先用源给的整本口径，没给就按各话求和。 */
    val totalPages: Int get() = if (bookTotalPages > 0) bookTotalPages else chapters.sumOf { it.pages.size }

    /** 本次计划里要下的页数（分话时只是剩下那几话）。 */
    val planPages: Int get() = chapters.sumOf { it.pages.size }
}

/**
 * 一话。
 *
 * @param id 站点自己的章节标识（picacg 是 `"1".."n"`）；单话源为 null
 * @param title 章节标题，只用于展示（清单里的 title 也优先用它）
 * @param dirName 这一话在下载目录下的子目录名（picacg 形如 `01-标题`）；null 用序号兜底
 * @param pages 这一话的页，顺序就是阅读顺序
 */
data class ChapterPlan(
    val id: String? = null,
    val title: String? = null,
    val dirName: String? = null,
    val pages: List<DownloadPage> = emptyList(),
)

/**
 * 非 E 站的下载取页器。
 *
 * 只回答一个问题：这本的第 1..N 页分别是什么 URL、带什么请求头、存成什么扩展名。
 * 落盘、断点、进度、CBZ、通知都在各平台的 runner 和现有 DownloadManager 里，
 * 每个源要写的代码就是「调自己 Repository 拿页表，转成 [DownloadPage]」。
 *
 * E 站不实现这个接口：它的分页要靠 H@H 节点、ptoken、原图兜底与 racing，
 * 走原来的 SpiderQueen，两边互不影响。
 */
interface SourceDownloader {
    /**
     * 这本要下的章节与页表；失败直接抛，由 runner 转成任务失败。
     *
     * 单话源返回一个 `id = null` 的 chapter；多话源（picacg）按阅读顺序返回多话，
     * 每话可以用 [ChapterPlan.dirName] 指定自己的子目录名。
     *
     * id 用 String：picacg 的 comic id 是 24 位十六进制，装不进 Long。
     * 需要数字的源自己 `toLongOrNull()`，拿不到就抛（由 runner 转成任务失败）。
     *
     * @param chapter 多话本的一话（picacg）；单话本传 null。
     */
    suspend fun plan(galleryId: String, chapter: String? = null): DownloadPlan

    /**
     * 这次取页失败是不是「直链过期」，值得换新直链再试一次。
     *
     * 默认 false：只有带时效令牌的源（picacg）才需要。判据由源自己给，
     * runner 不认识具体状态码。
     */
    fun isExpiredLink(failure: Throwable): Boolean = false

    /**
     * 回站点重取**这一话**的页表（直链过期时用）。
     *
     * @param chapterId 多话本的话 id；单话源传 null
     * @return 新的页表；拿不到返回 null（runner 就把这一页算失败）
     */
    suspend fun refreshChapter(galleryId: String, chapterId: String?): List<DownloadPage>? = null
}

/** 从 URL 或 mime 后缀里抠扩展名；抠不出来返回 null。 */
fun normalizeExtension(raw: String?): String? {
    val text = raw?.trim()?.lowercase() ?: return null
    if (text.isEmpty()) return null
    // 允许传 "image/webp"、"webp"、".webp" 三种写法
    val candidate = text.substringAfterLast('/').removePrefix(".")
    if (candidate.length !in 2..MAX_EXT_LENGTH) return null
    if (!candidate.all { it.isLetterOrDigit() }) return null
    // jpeg 统一成 jpg：文件名短一点，阅读器与 CBZ 校验都只认字母数字
    return if (candidate == "jpeg") "jpg" else candidate
}

/** URL 路径里的后缀（忽略 query）。 */
fun extensionFromUrl(url: String): String? {
    val path = url.substringBefore('?').substringBefore('#')
    val name = path.substringAfterLast('/')
    if (!name.contains('.')) return null
    return normalizeExtension(name.substringAfterLast('.'))
}

/** 这一页落盘该用的扩展名。 */
fun DownloadPage.extension(): String = normalizeExtension(ext) ?: extensionFromUrl(url) ?: DEFAULT_DOWNLOAD_EXT

/**
 * 断点计划：总页数 [total]，已经落盘的页号是 [existing]，返回还要下的页号（升序）。
 *
 * 越界的页号直接忽略（页数变少时老文件会留在目录里，不能因为多出来的文件就不下）。
 */
fun pendingPages(total: Int, existing: Set<Int>): List<Int> {
    if (total <= 0) return emptyList()
    return (0 until total).filter { it !in existing }
}

/**
 * 从目录里的文件名还原「第几页已有」。
 *
 * 只认 `%08d.<字母数字>` 的形状，`.tmp` 分片、`ComicInfo.xml`、`.cbz` 全部忽略。
 * 返回页号 → 字节数，字节数用于续传时先把已下的量算进进度。
 */
fun existingPages(names: List<String>, sizes: Map<String, Long> = emptyMap(), total: Int): Map<Int, Long> {
    if (total <= 0) return emptyMap()
    val result = LinkedHashMap<Int, Long>()
    names.forEach { name ->
        val dot = name.indexOf('.')
        if (dot != 8) return@forEach
        // 文件名是 `%08d`（页号 + 1），这里换回 0 基页号
        val index = (name.substring(0, dot).toIntOrNull() ?: return@forEach) - 1
        if (index !in 0 until total) return@forEach
        val ext = name.substring(dot + 1)
        if (ext.length !in 2..MAX_EXT_LENGTH || !ext.all { it.isLetterOrDigit() }) return@forEach
        // 下载中的分片（`%08d.tmp`）不算已下好
        if (ext == "tmp") return@forEach
        result[index] = sizes[name] ?: 0L
    }
    return result
}

/**
 * 章节落盘布局。
 *
 * 抽成纯函数是为了能在普通单测里锁住「单话源不建子目录」「多话源按 dirName 或序号建」
 * 「序号补零保证字典序等于阅读序」这三条，不用起设备。
 */
object ChapterLayout {
    /**
     * 这一单是不是多话。
     *
     * 判据不是 `size > 1`：只有一个章节但带了 id/dirName 的（比如 picacg 只有一话的本）
     * 也要按多话处理，否则它的目录会和别的本的章节布局不一致。
     */
    fun isMulti(plan: DownloadPlan): Boolean = plan.chapters.size > 1 || plan.chapters.any { it.id != null || it.dirName != null }

    /**
     * 这一话相对下载目录的子目录名；null 表示直接用书名目录（单话源）。
     *
     * [dirName] 里的路径分隔符会被替换掉：这个值来自源站，不能让它跳出下载目录。
     */
    fun relativeDir(plan: DownloadPlan, index: Int): String? {
        if (!isMulti(plan)) return null
        val chapter = plan.chapters.getOrNull(index) ?: return null
        val explicit = chapter.dirName?.let(::sanitize).orEmpty()
        if (explicit.isNotEmpty()) return explicit
        // 补零到两位：10 话以内字典序也等于阅读序，超过 99 话自然退化成三位
        return (index + 1).toString().padStart(2, '0')
    }

    /** 全局页号 → (话下标, 话内页号)；越界返回 null。 */
    fun locate(plan: DownloadPlan, globalIndex: Int): Pair<Int, Int>? {
        if (globalIndex < 0) return null
        var offset = 0
        plan.chapters.forEachIndexed { chapterIndex, chapter ->
            val size = chapter.pages.size
            if (globalIndex < offset + size) return chapterIndex to (globalIndex - offset)
            offset += size
        }
        return null
    }

    private fun sanitize(name: String): String = name.trim().replace('/', '_').replace('\\', '_').trim('.', ' ')
}
