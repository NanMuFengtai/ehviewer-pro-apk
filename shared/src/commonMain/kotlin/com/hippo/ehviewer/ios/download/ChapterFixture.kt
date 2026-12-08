package com.hippo.ehviewer.ios.download

import com.ehviewer.core.download.ChapterLayout
import com.ehviewer.core.download.ChapterPlan
import com.ehviewer.core.download.DownloadPage
import com.ehviewer.core.download.DownloadPlan
import com.ehviewer.core.download.extension
import com.hippo.ehviewer.ios.net.IosLog
import com.hippo.ehviewer.ios.source.Site
import okio.FileSystem
import okio.Path.Companion.toPath
import kotlin.time.Clock

/**
 * **只给冒烟用**：把一本已下载的书拆成两话，造一个多话下载目录。
 *
 * 为什么要这个：iOS 还没有 picacg 源（也就没有真正的多话本），而章节跳转要先能验。
 * Android 那边也是用构造目录验的。目录布局走 core 的 [ChapterLayout]：
 * `<gid-title>/01-第1話/0000000N.webp + pages.json`、`02-第2話/...`。
 *
 * 页内容复用 [sourceGalleryId] 已下载的图片（循环取），所以这里不做任何网络请求。
 */
object ChapterFixture {

    /** 造好的话（标题 + 每页的本地绝对路径）。 */
    data class Chapter(val title: String, val pages: List<String>)

    /**
     * 造两话（每话 [pagesPerChapter] 页）。返回 null 表示源下载不存在或页数不够。
     */
    fun createTwoChapters(
        site: Site,
        sourceGalleryId: String,
        targetGalleryId: String,
        title: String,
        pagesPerChapter: Int = 3,
    ): List<Chapter>? {
        val sourcePages = DownloadStore.chapterLocalPages(site, sourceGalleryId, 0) ?: return null
        if (sourcePages.isEmpty()) return null
        val fs = FileSystem.SYSTEM

        val relativeBase = DownloadLayout.dirName(site, targetGalleryId, title)
        val baseDir = "${DownloadDirs.root()}/$relativeBase".toPath()
        // 每次重建，避免上一轮的残留让「第几页」对不上
        runCatching { if (fs.exists(baseDir)) fs.deleteRecursively(baseDir) }
        fs.createDirectories(baseDir)

        val titles = listOf("第1話 前編", "第2話 後編")
        val plan = DownloadPlan(
            chapters = titles.mapIndexed { index, chapterTitle ->
                ChapterPlan(id = "${index + 1}", title = chapterTitle, dirName = "0${index + 1}-$chapterTitle")
            },
        )

        val created = ArrayList<Chapter>(titles.size)
        for (chapterIndex in titles.indices) {
            val dirName = ChapterLayout.relativeDir(plan, chapterIndex)
                ?: error("多话计划必须给出子目录")
            val dir = baseDir / dirName
            fs.createDirectories(dir)
            val pages = ArrayList<String>(pagesPerChapter)
            val downloadPages = ArrayList<DownloadPage>(pagesPerChapter)
            for (pageIndex in 0 until pagesPerChapter) {
                val source = sourcePages[(chapterIndex * pagesPerChapter + pageIndex) % sourcePages.size]
                val bytes = fs.read(source.toPath()) { readByteArray() }
                val name = DownloadLayout.pageName(pageIndex, "webp")
                fs.write(dir / name) { write(bytes) }
                pages += (dir / name).toString()
                // URL 只是清单里的占位：这些页永远走本地，不会去请求
                downloadPages += DownloadPage(
                    url = "local://fixture/${targetGalleryId}/$chapterIndex/$pageIndex.webp",
                    headers = emptyMap(),
                    ext = "webp",
                )
            }
            // 夹具也要写字节数：和真实下载同一条路径，多话本的完整性校验才验得到
            val sizes = downloadPages.indices.map { pageIndex ->
                runCatching {
                    FileSystem.SYSTEM.metadata(
                        dir / DownloadLayout.pageName(
                            pageIndex,
                            downloadPages[pageIndex].extension(),
                        ),
                    ).size
                }.getOrNull()
            }
            PagesManifest.write(
                dir = dir,
                site = site.name.lowercase(),
                galleryId = targetGalleryId,
                title = titles[chapterIndex],
                pages = downloadPages,
                savedAt = Clock.System.now().toEpochMilliseconds(),
                chapterId = "${chapterIndex + 1}",
                pageBytes = sizes,
            )
            created += Chapter(titles[chapterIndex], pages)
        }

        DownloadStore.register(site, targetGalleryId, title, relativeBase)
        DownloadStore.setProgress(site, targetGalleryId, titles.size * pagesPerChapter, titles.size * pagesPerChapter)
        DownloadStore.setState(site, targetGalleryId, DownloadState.FINISHED)
        IosLog.append("[fixture] two chapters -> $relativeBase pages=${titles.size * pagesPerChapter}")
        return created
    }
}
