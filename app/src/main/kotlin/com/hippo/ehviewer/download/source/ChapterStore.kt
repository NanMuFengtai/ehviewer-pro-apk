package com.hippo.ehviewer.download.source

import com.ehviewer.core.download.DEFAULT_DOWNLOAD_EXT
import com.ehviewer.core.download.DownloadManifest
import com.ehviewer.core.download.DownloadManifests
import com.ehviewer.core.download.extensionFromUrl
import com.ehviewer.core.download.normalizeExtension
import com.hippo.ehviewer.spider.perFilename
import com.hippo.ehviewer.util.AppLog
import java.util.concurrent.ConcurrentHashMap
import okio.Path

/** 本地已经下过的一话。 */
data class LocalChapter(
    /** 源自己的章节 id；单话源为 null。 */
    val id: String?,
    val title: String,
    val dir: Path,
    val manifest: DownloadManifest,
)

/**
 * 下载目录的章节视图。
 *
 * 布局（见 `docs/MULTI-SOURCE-DOWNLOAD.md` §4.1）：
 * - 单话源：`<书名>/pages.json` + `<书名>/00000001.webp`
 * - 多话源：`<书名>/<话目录>/pages.json` + `<书名>/<话目录>/00000001.jpg`
 *
 * 查某一话时按这个顺序找：
 * 1. 清单里的 `chapterId` 完全相等（新下载的文件都有）
 * 2. 目录名前缀等于补零序号（`01`、`02`…，老文件没写 chapterId 时的兜底）
 * 3. 根目录自己有清单（单话源下载，没有子目录）
 *
 * 全部不命中返回 null——调用方回网络，**不会**拿别的话的页凑数（这是「第 2 话不能读到
 * 第 1 话的 00000001.jpg」那条）。特别注意：**不允许「只有一个话目录就随便对上」**，
 * 否则一本下了第 1 话、用户切到第 5 话时会读到第 1 话的图。
 */
class ChapterStore(
    val root: Path,
    private val io: StoreIo = AndroidStoreIo,
) {
    /** 根目录自己的清单（单话源下载）。 */
    fun single(): LocalChapter? {
        if (!io.isDirectory(root)) return null
        val manifest = manifestIn(root) ?: return null
        return LocalChapter(id = manifest.chapterId, title = manifest.title, dir = root, manifest = manifest)
    }

    /** 全部本地章节：单话源的根目录算一个，子目录里有清单的各算一个。 */
    fun chapters(): List<LocalChapter> {
        val result = mutableListOf<LocalChapter>()
        single()?.let { result += it }
        io.listNames(root)
            .sorted()
            .forEach { name ->
                val dir = root / name
                if (!io.isDirectory(dir)) return@forEach
                val manifest = manifestIn(dir) ?: return@forEach
                result += LocalChapter(
                    id = manifest.chapterId ?: chapterIdFromDirName(name),
                    title = manifest.title,
                    dir = dir,
                    manifest = manifest,
                )
            }
        // 根目录的单话排在前面，其余按目录名（补零序号保证字典序=阅读序）
        return result.sortedWith(compareBy({ it.dir != root }, { it.dir.name }))
    }

    /** 找某一话；[chapterId] 为 null 表示「没指定，随便哪话都行」（单话调用方）。 */
    fun find(chapterId: String?): LocalChapter? {
        val all = chapters()
        if (all.isEmpty()) return null
        if (chapterId == null) return all.first()
        // 1. 清单里的 chapterId
        all.firstOrNull { it.id == chapterId }?.let { return it }
        // 2. 目录名前缀（老文件没写 chapterId）
        val order = chapterId.toIntOrNull()
        if (order != null) {
            val prefix = order.toString().padStart(2, '0')
            all.firstOrNull { it.dir.name.startsWith(prefix) }?.let { return it }
        }
        // 3. 单话源：根目录自己就是这一话（有子目录时不会命中）
        all.firstOrNull { it.dir == root }?.let { return it }
        // 4. 剩下的都不算：宁可不读，也不串页
        return null
    }

    /** 这一话的第 [index] 页的本地文件；没有返回 null（调用方回网络）。 */
    fun page(chapterId: String?, index: Int): Path? {
        val chapter = find(chapterId) ?: return null
        val page = chapter.manifest.pages.getOrNull(index) ?: return null
        val ext = normalizeExtension(page.ext) ?: extensionFromUrl(page.url) ?: DEFAULT_DOWNLOAD_EXT
        val file = chapter.dir / perFilename(index, ext)
        if (!io.exists(file)) return null
        val size = io.size(file)
        // 清单记了字节数就比对：被截断/替换的图不能当成功，交回调用方回网络或出错误页
        if (!pageSizeAcceptable(page.bytes, size)) {
            AppLog.w(TAG, "page ${index + 1} size mismatch: recorded=${page.bytes} actual=$size")
            return null
        }
        return file
    }

    /**
     * 老清单（没有 `bytes`）补齐：能读到文件大小的补写回去。
     *
     * 返回补了多少页。同一个根目录一台设备只跑一次（[backfilledRoots]），
     * 免得每次打开阅读器都重写一遍 pages.json。
     */
    fun ensureBytesBackfilled(): Int {
        if (!backfilledRoots.add(root)) return 0
        var fixed = 0
        runCatching {
            for (chapter in chapters()) {
                val manifest = chapter.manifest
                if (manifest.pages.all { it.bytes != null }) continue
                val pages = manifest.pages.mapIndexed { index, page ->
                    if (page.bytes != null) return@mapIndexed page
                    val ext = normalizeExtension(page.ext) ?: extensionFromUrl(page.url) ?: DEFAULT_DOWNLOAD_EXT
                    val size = io.size(chapter.dir / perFilename(index, ext)) ?: return@mapIndexed page
                    fixed++
                    page.copy(bytes = size)
                }
                if (pages.any { it.bytes != null }) {
                    DownloadManifests.write(chapter.dir, manifest.copy(pages = pages))
                }
            }
        }.onFailure { AppLog.w(TAG, "backfill bytes failed", it) }
        if (fixed > 0) AppLog.i(TAG, "backfilled $fixed page size(s) under $root")
        return fixed
    }

    /** 这一话本地有几页可读（缺的页会回网络，所以只用于「是否够离线」的判断）。 */
    fun completePages(chapterId: String?): Int {
        val chapter = find(chapterId) ?: return 0
        return completePages(chapter)
    }

    /** 已经拿到这一话时用这个重载，省掉再扫一遍目录。 */
    fun completePages(chapter: LocalChapter): Int = chapter.manifest.pages.indices.count { index ->
        val page = chapter.manifest.pages[index]
        val ext = normalizeExtension(page.ext) ?: extensionFromUrl(page.url) ?: DEFAULT_DOWNLOAD_EXT
        io.exists(chapter.dir / perFilename(index, ext))
    }

    private fun manifestIn(dir: Path): DownloadManifest? {
        val file = dir / DownloadManifests.FILE_NAME
        val text = io.readText(file) ?: return null
        return DownloadManifests.parse(text)
    }

    private fun chapterIdFromDirName(name: String): String? {
        val prefix = name.substringBefore('-').substringBefore('_').trim()
        return prefix.toIntOrNull()?.toString()
    }
}

private const val TAG = "ChapterStore"

/** 一个根目录只补齐一次。 */
private val backfilledRoots = ConcurrentHashMap.newKeySet<Path>()

/**
 * 清单记的字节数是否可接受。
 *
 * - 老清单没有记录（null/0）：通过，行为与以前一致；
 * - 文件读不到：不接受；
 * - 比记录大：文件被换了，不接受；
 * - 小于记录的 90%：判截断（截断的 jpg 会被 BitmapFactory 宽容解成灰图，不能当成功）。
 */
internal fun pageSizeAcceptable(recorded: Long?, actual: Long?): Boolean {
    if (recorded == null || recorded <= 0) return true
    if (actual == null || actual <= 0) return false
    if (actual > recorded) return false
    return actual >= recorded * 9 / 10
}
