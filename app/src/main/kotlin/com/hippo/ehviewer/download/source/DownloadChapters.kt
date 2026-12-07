package com.hippo.ehviewer.download.source

import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.download.downloadLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okio.Path

/** 下载页上的一话：章节 id（阅读器用它定位）+ 章节名 + 本地页数。 */
data class DownloadChapterLine(val id: String?, val title: String, val pages: Int)

/** 一个下载目录里的章节清单。 */
data class DownloadChapterSummary(val chapters: List<DownloadChapterLine>) {
    val chapterCount: Int get() = chapters.size
    val totalPages: Int get() = chapters.sumOf { it.pages }
}

/**
 * 从下载目录读章节信息，给下载页显示「N 話」用。
 *
 * **只读本地的 `<书名>/<话目录>/pages.json`，全程不联网**——断网、飞行模式都照样显示，
 * 下载页因此不需要新增加载失败/重试这类状态。
 *
 * 单话源（hitomi / 绅漫）的清单在书名目录根上、没有话目录，这里直接返回 null，
 * 卡片保持原来的「6P」，不额外多出一行章节。
 */
object DownloadChapters {
    /** 读一个下载根目录；纯读文件，单测里传 [FileSystemStoreIo]。 */
    fun read(root: Path, io: StoreIo = AndroidStoreIo): DownloadChapterSummary? {
        if (!io.isDirectory(root)) return null
        val store = ChapterStore(root, io)
        // 根目录自己有清单 = 单话源布局，没有「话」这一层
        if (store.single() != null) return null
        val chapters = runCatching { store.chapters() }.onFailure {
            // 清单字段写错（比如 chapterId 写成数字）会让整份清单解析失败。以前这里是静默的，
            // 设备上「字段类型写错」和「根本没有话目录」长得一模一样；打一行能分开。
            logcat(LogPriority.WARN) { "chapters($root) failed: ${it.javaClass.simpleName}: ${it.message}" }
        }.getOrNull().orEmpty()
        if (chapters.isEmpty()) return null
        return DownloadChapterSummary(
            chapters.map { local ->
                DownloadChapterLine(
                    // 清单里的 chapterId；老文件没有就是目录名前缀，都没有就是 null（这行不点）
                    id = local.id,
                    // 章节名取清单里的 title；老文件没写或为空就用目录名
                    title = local.title.ifBlank { local.dir.name },
                    pages = local.manifest.pages.size,
                )
            },
        )
    }

    /** 给 UI 用：按条目的下载目录读一次，没目录/没清单返回 null。 */
    suspend fun of(info: DownloadInfo): DownloadChapterSummary? {
        val dirname = info.dirname ?: return null
        return withContext(Dispatchers.IO) { read(downloadLocation / dirname) }
    }
}
