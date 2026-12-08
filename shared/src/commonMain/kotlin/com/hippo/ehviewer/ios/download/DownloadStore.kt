package com.hippo.ehviewer.ios.download

import com.ehviewer.core.download.DownloadManifest
import com.ehviewer.core.download.PageIntegrity
import com.ehviewer.core.download.DEFAULT_DOWNLOAD_EXT
import com.ehviewer.core.download.extensionFromUrl
import com.ehviewer.core.download.normalizeExtension
import com.hippo.ehviewer.ios.net.AppJson
import com.hippo.ehviewer.ios.net.IosLog
import com.hippo.ehviewer.ios.source.Site
import com.hippo.ehviewer.ios.store.Prefs
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

/**
 * 下载状态。数值和 Android 的下载状态语义对齐（0 无 / 1 等待 / 2 下载中 / 3 暂停 / 4 完成 / 5 失败），
 * 方便以后两端口径一致（虽然 iOS 不写 Room，状态只在本机）。
 */
enum class DownloadState(val code: Int, val label: String) {
    NONE(0, "未下载"),
    WAIT(1, "等待"),
    DOWNLOADING(2, "下载中"),
    PAUSED(3, "已暂停"),
    FINISHED(4, "已完成"),
    ERROR(5, "失败"),
    ;

    companion object {
        fun of(code: Int?): DownloadState = entries.firstOrNull { it.code == code } ?: NONE
    }
}

/**
 * iOS 的下载状态与目录索引。
 *
 * 全放 [Prefs]（iOS 不碰 Room，和阅读进度、本地收藏同一个取舍）：
 * `download.dir.<SITE>.<gid>` 目录名、`download.state.*` 状态、`download.done/total.*` 进度、
 * `download.title.*` 标题、`download.index` 枚举用索引（读取时自愈）。
 *
 * 目录名的绝对路径由 [DownloadDirs.root] + 索引里的相对目录拼出来，**不存绝对路径**：
 * iOS 的容器路径在安装/升级时可能变（模拟器和真机都见过），存相对目录才不会一升级就全失联。
 */
object DownloadStore {
    private const val INDEX = "download.index"

    data class Entry(
        val site: Site,
        val galleryId: String,
        val title: String,
        val state: DownloadState,
        val done: Int,
        val total: Int,
        val dir: String,
    )

    private fun key(prefix: String, site: Site, galleryId: String) = "$prefix.${site.name}.$galleryId"

    private fun dirKey(site: Site, galleryId: String) = key("download.dir", site, galleryId)
    private fun stateKey(site: Site, galleryId: String) = key("download.state", site, galleryId)
    private fun doneKey(site: Site, galleryId: String) = key("download.done", site, galleryId)
    private fun totalKey(site: Site, galleryId: String) = key("download.total", site, galleryId)
    private fun titleKey(site: Site, galleryId: String) = key("download.title", site, galleryId)

    /** 下载目录的绝对路径；没登记过就是 null。 */
    fun dirOf(site: Site, galleryId: String): String? =
        Prefs.getString(dirKey(site, galleryId))
            ?.takeIf { it.isNotBlank() }
            ?.let { "${DownloadDirs.root()}/$it" }

    fun dirPathOf(site: Site, galleryId: String): Path? = dirOf(site, galleryId)?.toPath()

    fun register(site: Site, galleryId: String, title: String, relativeDir: String) {
        Prefs.putString(dirKey(site, galleryId), relativeDir)
        Prefs.putString(titleKey(site, galleryId), title)
        val keys = index().toMutableList()
        val token = "${site.name}|$galleryId"
        if (token !in keys) {
            keys.add(0, token)
            Prefs.putString(INDEX, AppJson.encodeToString(keys))
        }
    }

    fun stateOf(site: Site, galleryId: String): DownloadState =
        DownloadState.of(Prefs.getString(stateKey(site, galleryId))?.toIntOrNull())

    fun setState(site: Site, galleryId: String, state: DownloadState) {
        Prefs.putString(stateKey(site, galleryId), state.code.toString())
    }

    fun progressOf(site: Site, galleryId: String): Pair<Int, Int> {
        val done = Prefs.getString(doneKey(site, galleryId))?.toIntOrNull() ?: 0
        val total = Prefs.getString(totalKey(site, galleryId))?.toIntOrNull() ?: 0
        return done to total
    }

    fun setProgress(site: Site, galleryId: String, done: Int, total: Int) {
        Prefs.putString(doneKey(site, galleryId), done.toString())
        Prefs.putString(totalKey(site, galleryId), total.toString())
    }

    fun titleOf(site: Site, galleryId: String): String =
        Prefs.getString(titleKey(site, galleryId)).orEmpty()

    private fun index(): List<String> {
        val raw = Prefs.getString(INDEX) ?: return emptyList()
        return runCatching { AppJson.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())
    }

    /** 全部下载（新登记的在前）；[onlySite] 非空时只列这个站点的。顺手剔掉目录已经不在的条目。 */
    fun all(onlySite: Site? = null): List<Entry> {
        val kept = ArrayList<String>(index().size)
        val result = ArrayList<Entry>(index().size)
        for (token in index()) {
            val siteName = token.substringBefore('|', "")
            val galleryId = token.substringAfter('|', "")
            val entrySite = runCatching { Site.valueOf(siteName) }.getOrNull() ?: continue
            if (galleryId.isBlank()) continue
            val dir = Prefs.getString(dirKey(entrySite, galleryId)) ?: continue
            val (done, total) = progressOf(entrySite, galleryId)
            kept.add(token)
            // 站内隔离：下载页只看当前站点；但索引要保留全部，别把别的站删掉
            if (onlySite != null && entrySite != onlySite) continue
            result.add(
                Entry(
                    site = entrySite,
                    galleryId = galleryId,
                    title = titleOf(entrySite, galleryId),
                    state = stateOf(entrySite, galleryId),
                    done = done,
                    total = total,
                    dir = dir,
                ),
            )
        }
        if (kept.size != index().size) Prefs.putString(INDEX, AppJson.encodeToString(kept))
        return result
    }

    /** 删掉一本下载（默认连文件一起删）。 */
    fun remove(site: Site, galleryId: String, deleteFiles: Boolean = true) {
        if (deleteFiles) {
            dirPathOf(site, galleryId)?.let { path ->
                runCatching {
                    if (FileSystem.SYSTEM.exists(path)) FileSystem.SYSTEM.deleteRecursively(path)
                }
            }
        }
        Prefs.remove(dirKey(site, galleryId))
        Prefs.remove(stateKey(site, galleryId))
        Prefs.remove(doneKey(site, galleryId))
        Prefs.remove(totalKey(site, galleryId))
        Prefs.remove(titleKey(site, galleryId))
        Prefs.putString(
            INDEX,
            AppJson.encodeToString(index().filterNot { it == "${site.name}|$galleryId" }),
        )
    }

    /**
     * 启动时调用：上次被系统杀掉/强制退出时状态会停在「下载中」，这里统一改成「已暂停」，
     * 不然下载页会永远显示在下。
     */
    fun markInterruptedAsPaused() {
        for (entry in all()) {
            if (entry.state == DownloadState.DOWNLOADING || entry.state == DownloadState.WAIT) {
                setState(entry.site, entry.galleryId, DownloadState.PAUSED)
            }
        }
    }

    /**
     * 状态自愈：文件其实都在、状态却停在「已暂停/失败」的（比如续传时被系统杀过），
     * 校正成「已完成」。不然下载页会显示「继续」、导出按钮也不出现，用户以为没下完。
     */
    fun repairCompleted() {
        for (entry in all()) {
            if (entry.state == DownloadState.FINISHED) continue
            val pages = localPages(entry.site, entry.galleryId) ?: continue
            setProgress(entry.site, entry.galleryId, pages.size, pages.size)
            setState(entry.site, entry.galleryId, DownloadState.FINISHED)
            IosLog.append("[download] repaired ${entry.site.name}:${entry.galleryId} -> FINISHED (${pages.size})")
        }
    }

    /**
     * 打开下载页时调用：状态写着「下载中」但引擎没有在跑（比如退后台被挂起后再回来），
     * 就改成「已暂停」，让用户看到「继续」而不是一个永远不动的进度条。
     */
    fun reconcileRunning(isRunning: Boolean) {
        for (entry in all()) {
            if (entry.state == DownloadState.DOWNLOADING && !isRunning) {
                setState(entry.site, entry.galleryId, DownloadState.PAUSED)
            }
        }
    }

    /** 一话的落盘目录 + 它的清单（CBZ 导出与阅读器共用）。 */
    data class ChapterFiles(val dir: Path, val manifest: DownloadManifest)

    /**
     * 这本的章节（按阅读顺序）。
     *
     * 单话源就是书名目录里那份清单；多话源是各子目录（`01-…`/`02-…`）。
     * 章节顺序优先看清单里的 `chapterId`（数字小的在前），没有就按子目录名排序（补零保证字典序）。
     * 目录缺失或清单读不出来就返回空列表。
     */
    fun chapters(site: Site, galleryId: String): List<ChapterFiles> {
        val base = dirPathOf(site, galleryId) ?: return emptyList()
        val fs = FileSystem.SYSTEM
        PagesManifest.read(base)?.let { return listOf(ChapterFiles(base, it)) }

        val dirs = runCatching { fs.listOrNull(base) }.getOrNull().orEmpty()
            .filter { dir -> runCatching { fs.metadata(dir).isDirectory }.getOrDefault(false) }
        val manifests = dirs.mapNotNull { dir -> PagesManifest.read(dir)?.let { ChapterFiles(dir, it) } }
        return manifests.sortedWith(
            compareBy(
                { it.manifest.chapterId?.toIntOrNull() ?: Int.MAX_VALUE },
                { it.dir.name },
            ),
        )
    }

    /**
     * 阅读器用：这本下完了吗？下完了返回每页的本地绝对路径（阅读顺序），否则 null。
     *
     * 任一话缺清单或缺页都返回 null —— 宁可整本回网络，也不要半本本地半本远程。
     */
    fun localPages(site: Site, galleryId: String): List<String>? {
        val chapters = chapters(site, galleryId)
        if (chapters.isEmpty()) return null
        val all = ArrayList<String>()
        for (chapter in chapters) {
            all += pathsOf(chapter.dir, chapter.manifest) ?: return null
        }
        return all.takeIf { it.isNotEmpty() }
    }

    /**
     * 已下载的每一话：章节 id → 页数。
     *
     * 只算「清单有页、每页文件都在」的话（半截话不算已下载），和 Android 的
     * `isChapterComplete` 判据一致。单话源的清单没有 `chapterId`，返回空 map。
     */
    fun chapterPageCounts(site: Site, galleryId: String): Map<String, Int> =
        chapters(site, galleryId).mapNotNull { chapter ->
            val id = chapter.manifest.chapterId ?: return@mapNotNull null
            val pages = pathsOf(chapter.dir, chapter.manifest) ?: return@mapNotNull null
            id to pages.size
        }.toMap()

    /** 已整话下完的章节 id（整本下载时用来跳过，单话下载时用来判断「已经下过」）。 */
    fun downloadedChapterIds(site: Site, galleryId: String): Set<String> =
        chapterPageCounts(site, galleryId).keys

    /** 磁盘上已下载的页数（各话清单页数之和）；删了某话就跟着变小。 */
    fun downloadedPageTotal(site: Site, galleryId: String): Int =
        chapters(site, galleryId).sumOf { chapter -> pathsOf(chapter.dir, chapter.manifest)?.size ?: 0 }

    /**
     * 删掉某一话（Android 的「删这一话」）。
     *
     * 规则和 Android 一致：**一话都不剩时整条下载记录撤掉**（不留 0 页空记录、不留空目录）。
     * 返回 true 表示还有别的話、记录还在；false 表示整条已撤。
     */
    fun removeChapter(site: Site, galleryId: String, chapterId: String): Boolean {
        val base = dirPathOf(site, galleryId) ?: return false
        val target = chapters(site, galleryId).firstOrNull { it.manifest.chapterId == chapterId }
        if (target != null) {
            runCatching {
                val fs = FileSystem.SYSTEM
                // 单话源（清单在根目录）删整本；多话源只删那一话的子目录
                if (target.dir == base) {
                    if (fs.exists(base)) fs.deleteRecursively(base)
                } else if (fs.exists(target.dir)) {
                    fs.deleteRecursively(target.dir)
                }
            }
        }
        val left = chapters(site, galleryId).count { pathsOf(it.dir, it.manifest) != null }
        if (left == 0) {
            remove(site, galleryId)
            return false
        }
        val pages = downloadedPageTotal(site, galleryId)
        setProgress(site, galleryId, pages, pages)
        setState(site, galleryId, DownloadState.FINISHED)
        IosLog.append("[download] removed chapter $chapterId ${site.name}:$galleryId -> ${left} left, ${pages}P")
        return true
    }

    /** 只要某一话的本地页（阅读器按章节读盘用）。 */
    fun chapterLocalPages(site: Site, galleryId: String, chapterIndex: Int): List<String>? {
        val chapter = chapters(site, galleryId).getOrNull(chapterIndex) ?: return null
        return pathsOf(chapter.dir, chapter.manifest)
    }

    /**
     * 清单里每一页的本地路径；**有一页不完整就整本回 null**（宁可回网络，也不半本本地半本远程）。
     *
     * 「完整」的判据在 core 的 [PageIntegrity]：清单记了 `bytes` 就比字节数（少 10% 以上算截断），
     * 老清单没记就只要求文件存在且非空。截断的图交给 Coil 会解出灰图/1×1，看着像「加载成功」，
     * 所以必须在进阅读器之前拦掉。
     */
    private fun pathsOf(dir: Path, manifest: DownloadManifest): List<String>? {
        if (manifest.pages.isEmpty()) return null
        val fs = FileSystem.SYSTEM
        val out = ArrayList<String>(manifest.pages.size)
        for ((index, page) in manifest.pages.withIndex()) {
            // core 的 ext 可空：按 URL 后缀兜底，再不行用默认扩展名（和 core 的 isComplete 同口径）
            val ext = normalizeExtension(page.ext) ?: extensionFromUrl(page.url) ?: DEFAULT_DOWNLOAD_EXT
            val path = dir / DownloadLayout.pageName(index, ext)
            if (!fs.exists(path)) {
                IosLog.append("[download] missing page ${index + 1} ${dir.name} -> 回网络")
                return null
            }
            // okio 的 FileMetadata.size 是 Long?（有些平台拿不到），拿不到就当 0 -> 判不完整
            val size = runCatching { fs.metadata(path).size }.getOrNull() ?: 0L
            if (!PageIntegrity.isIntact(page.bytes, size)) {
                IosLog.append(
                    "[download] corrupt page ${index + 1} ${dir.name} " +
                        "size=$size expected=${page.bytes} -> 回网络",
                )
                return null
            }
            out.add(path.toString())
        }
        return out
    }
}
