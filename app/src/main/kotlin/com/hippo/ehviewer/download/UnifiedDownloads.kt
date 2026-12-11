package com.hippo.ehviewer.download

import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.model.SiteKey
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.download.source.DownloadDirs
import com.hippo.ehviewer.nhentai.NhentaiDownload
import com.hippo.ehviewer.util.AppLog
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import splitties.init.appCtx

private const val TAG = "UnifiedDownloads"

/**
 * 统一下载条目：五源的下载记录合成一张列表，每行带源标记。
 *
 * **只读聚合**：这一层不写库、不改目录、不碰下载器。`downloadedPages` 与
 * [onDiskSizeBytes] 都是**扫盘算出来的现值**，不是库里的历史数字——库里的
 * `DOWNLOADS` 没有 `finished` 列（重启后恒为 0），拿它显示会一直是「未启动」。
 */
data class UnifiedDownloadEntry(
    val source: String,
    val siteIndex: Int,
    /** 能回详情的 id 文本（哔咔是 24 位 ObjectId 原文）。 */
    val galleryId: String,
    /** 数据库 `(SITE, GID)` 口径；拿不到为 0。 */
    val gid: Long,
    val title: String,
    val downloadedPages: Int,
    val totalPages: Int,
    /** 复用 `DownloadInfo.STATE_*`：0 未启动 / 1 等待 / 2 下载中 / 3 完成 / 4 失败。 */
    val state: Int,
    /** 盘上占用字节；目录不存在或算不出来是 -1。 */
    val onDiskSizeBytes: Long,
    val addedAt: Long,
    val dirname: String? = null,
) {
    val key: String get() = "$source:$galleryId"

    /** 完成度 0..1；总页数未知返回 0（UI 画进度条别除零）。 */
    val progress: Float
        get() = if (totalPages <= 0) 0f else (downloadedPages.toFloat() / totalPages).coerceIn(0f, 1f)
}

/** 一个能吐出下载条目的源。 */
interface UnifiedDownloadSource {
    suspend fun entries(): List<UnifiedDownloadEntry>
}

/**
 * 统一下载清单（只读）。
 *
 * 各源读各自的清单：E 站 / hitomi / htmanga / 哔咔共用一个 `DownloadManager`（Room），
 * nhentai 读自己的 `downloads.json`，禁漫**没有下载清单**（只有阅读器缓存预热，
 * 见 `JmDownloader` 注释），所以它对这张表贡献空列表——不是漏了，是它确实没有可列的东西。
 */
object UnifiedDownloads {
    /** 全部下载条目，按加入时间倒序。[sources] 用 `SiteKey` 字符串过滤，null 表示全部。 */
    suspend fun all(sources: Set<String>? = null): List<UnifiedDownloadEntry> = allFrom(defaultSources(), sources)

    suspend fun count(sources: Set<String>? = null): Int = all(sources).size

    internal suspend fun allFrom(
        providers: List<UnifiedDownloadSource>,
        sources: Set<String>? = null,
    ): List<UnifiedDownloadEntry> {
        val all = providers.flatMap { provider ->
            runCatching { provider.entries() }.getOrElse { error ->
                AppLog.w(TAG, "读取下载清单失败（${provider::class.simpleName}），跳过这个源", error)
                emptyList()
            }
        }
        return mergeDownloads(all, sources)
    }

    internal fun defaultSources(): List<UnifiedDownloadSource> = listOf(
        SharedDownloadSource.shared(),
        NhentaiDownloadSource.files(),
        JmDownloadSource,
    )
}

/**
 * 合并 / 过滤 / 去重 / 排序（纯函数）。
 *
 * 排序按加入时间倒序，同时间用 key 兜底保证稳定——合并列表分页时不稳定排序一定会
 * 出现「第二页重复第一条」。
 */
internal fun mergeDownloads(
    entries: List<UnifiedDownloadEntry>,
    sources: Set<String>?,
): List<UnifiedDownloadEntry> {
    val filtered = if (sources == null) entries else entries.filter { it.source in sources }
    val latest = LinkedHashMap<String, UnifiedDownloadEntry>(filtered.size)
    filtered.forEach { entry ->
        val existing = latest[entry.key]
        // 同一本被两个源都记过（跨源同 gid）时按 key 分开；同 key 只可能来自同一个源重复列出，
        // 留加入时间更新的那条。
        if (existing == null || entry.addedAt > existing.addedAt) latest[entry.key] = entry
    }
    return latest.values.sortedWith(
        compareByDescending<UnifiedDownloadEntry> { it.addedAt }.thenBy { it.key },
    )
}

/**
 * E 站 / hitomi / htmanga / 哔咔：共用的 `DownloadManager` + 下载目录。
 *
 * 目录由 [DownloadDirs] 查库得到（`DOWNLOADS.DIRNAME`），盘上页数按文件名数，
 * 目录大小递归累加——两者都不信任库里的数字。
 */
internal class SharedDownloadSource(
    private val infos: () -> List<DownloadInfo>,
    private val dirOf: suspend (DownloadInfo) -> File?,
) : UnifiedDownloadSource {
    override suspend fun entries(): List<UnifiedDownloadEntry> = withContext(Dispatchers.IO) {
        infos().map { info ->
            val dir = runCatching { dirOf(info) }.getOrNull()
            val pages = if (dir == null) 0 else countPageFiles(dir)
            UnifiedDownloadEntry(
                source = info.site,
                siteIndex = siteIndexOf(info.site),
                galleryId = info.gidText ?: info.gid.toString(),
                gid = info.gid,
                title = info.title.orEmpty(),
                downloadedPages = pages,
                totalPages = info.pages.coerceAtLeast(0),
                state = info.state,
                onDiskSizeBytes = if (dir == null) -1 else dirSizeBytes(dir),
                addedAt = info.downloadInfo.time,
                dirname = info.dirname,
            )
        }
    }

    companion object {
        fun shared(): SharedDownloadSource = SharedDownloadSource(
            infos = { DownloadManager.downloadInfoList },
            dirOf = { info -> DownloadDirs.warm(info.site, info.gid)?.toFile() },
        )
    }
}

/** nhentai：清单在 `files/nhentai/downloads.json`，页图在 `files/nhentai/downloads/<id>/`。 */
internal class NhentaiDownloadSource(
    private val indexFile: File,
    private val rootDir: File,
) : UnifiedDownloadSource {
    override suspend fun entries(): List<UnifiedDownloadEntry> = withContext(Dispatchers.IO) {
        readNhentaiDownloads(indexFile).map { item ->
            val dir = File(rootDir, item.id.toString())
            UnifiedDownloadEntry(
                source = SiteKey.NHENTAI,
                siteIndex = Sites.NHENTAI,
                galleryId = item.id.toString(),
                gid = item.id,
                title = item.detail.displayTitle,
                downloadedPages = if (item.completed) item.total else countPageFiles(dir),
                totalPages = item.total,
                state = if (item.completed) DownloadInfo.STATE_FINISH else DownloadInfo.STATE_NONE,
                onDiskSizeBytes = if (dir.isDirectory) dirSizeBytes(dir) else -1,
                addedAt = item.addedAt,
                dirname = item.id.toString(),
            )
        }
    }

    companion object {
        fun files(): NhentaiDownloadSource = NhentaiDownloadSource(
            indexFile = File(appCtx.filesDir, "nhentai/downloads.json"),
            rootDir = File(appCtx.filesDir, "nhentai/downloads"),
        )
    }
}

/**
 * 禁漫：**没有下载清单**。
 *
 * 现在的「下载」只是 `JmDownloader` 往阅读器缓存里预热（`cache/jm4/<本子>/<章节>/`），
 * 没有记录、没有断点、没有导出，所以这里诚实地返回空列表。等禁漫接入
 * `SourceDownloadRunner` 那一套（和 hitomi / 哔咔一样）再补实现，
 * 别在这里拿缓存目录硬凑——那会把「看过几页」冒充成「下载过」。
 */
internal object JmDownloadSource : UnifiedDownloadSource {
    override suspend fun entries(): List<UnifiedDownloadEntry> = emptyList()
}

private val downloadsJson = Json { ignoreUnknownKeys = true }

/** 读 nhentai 下载清单；文件不存在或内容坏掉按空处理。 */
internal fun readNhentaiDownloads(file: File): List<NhentaiDownload> {
    if (!file.isFile) return emptyList()
    return runCatching { downloadsJson.decodeFromString<List<NhentaiDownload>>(file.readText()) }
        .onFailure { AppLog.w(TAG, "nhentai 下载清单读失败：${file.name}", it) }
        .getOrDefault(emptyList())
}

private val PAGE_FILE = Regex("""^\d{8}\.\w+$""")

/**
 * 目录里真正的页文件数（递归）。
 *
 * 布局来自 `docs/MULTI-SOURCE-DOWNLOAD.md` §4.1：单话源在根目录直接放 `00000001.webp`，
 * 多话源在 `<本子>/<话>/` 下放同样的名字（`perFilename` 是 `%08d.ext`）。
 * 只数这个形状的文件，`pages.json`、`.nomedia`、临时文件都不算。
 */
internal fun countPageFiles(dir: File): Int {
    if (!dir.isDirectory) return 0
    var count = 0
    dir.listFiles()?.forEach { file ->
        if (file.isDirectory) {
            count += countPageFiles(file)
        } else if (PAGE_FILE.matches(file.name)) {
            count++
        }
    }
    return count
}

/** 目录占用字节（递归）；目录不存在返回 -1。 */
internal fun dirSizeBytes(dir: File): Long {
    if (!dir.isDirectory) return -1
    var total = 0L
    dir.walkTopDown().forEach { file -> if (file.isFile) total += file.length() }
    return total
}

internal fun siteIndexOf(source: String): Int = Sites.indexOf(source)
