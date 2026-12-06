package com.hippo.ehviewer.download.source

/**
 * 一个下载任务要下什么。
 *
 * 单话源（hitomi、绅士漫画、E 站）返回一个 `id = null` 的 [ChapterPlan]；
 * 多话源（picacg）按阅读顺序返回多话，runner 依次下、每话落一个子目录。
 */
data class DownloadPlan(
    val chapters: List<ChapterPlan>,
) {
    /** 整本的页数（各话之和），进度的分母用它。 */
    val totalPages: Int get() = chapters.sumOf { it.pages.size }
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
