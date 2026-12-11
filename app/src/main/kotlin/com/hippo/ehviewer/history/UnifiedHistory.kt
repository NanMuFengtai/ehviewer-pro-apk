package com.hippo.ehviewer.history

import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.picacg.PicacgId
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.jm.JmHistoryEntry
import com.hippo.ehviewer.nhentai.NhentaiHistoryEntry
import com.hippo.ehviewer.picacg.PicacgHistoryEntry
import com.hippo.ehviewer.util.AppLog
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import splitties.init.appCtx

private const val TAG = "UnifiedHistory"

/**
 * 统一历史条目：五源的阅读记录在 UI 上合成一张列表，每行带上它来自哪个源。
 *
 * **只读聚合**：所有源都读它自己原本那份存储（E 站 `HISTORY` 表、另外三家各自的
 * `history.json`），不搬家、不改表、不做迁移。老数据一个字节都不动，这一层只负责
 * 「读出来、拼一起、排好序、分好页」。
 *
 * 字段口径：
 * - [source] 用 [SiteKey] 的字符串（`eh` / `nhentai` / `jm` / `picacg`），跨端稳定；
 * - [siteIndex] 是 app 里的 [Sites] 常量，UI 切源/回详情用它；
 * - [galleryId] 是**原样可回详情**的 id 文本：E 站 / nhentai / 禁漫是数字串，
 *   哔咔是 24 位十六进制 ObjectId 原文（它的 `GID` 只存前 15 位，反推不回来）；
 * - [gid] 是数据库 `(SITE, GID)` 口径的值，哔咔是 id 前 15 位转成的 Long，
 *   拿不到就是 0（UI 别拿它当唯一键）；
 * - [page] 是**已读到第几页（0 基）**，没有进度记录就是 0；[total] 未知就是 0。
 */
data class UnifiedHistoryEntry(
    val source: String,
    val siteIndex: Int,
    val galleryId: String,
    val gid: Long,
    val title: String,
    val page: Int = 0,
    val total: Int = 0,
    val updatedAt: Long = 0,
    val coverUrl: String? = null,
    /** E 站的缩略图 key（不是 URL）：UI 用 `keyToUrl` 拼，别直接当 URL 用。 */
    val thumbKey: String? = null,
    val token: String? = null,
    val chapterId: String? = null,
) {
    /** 去重键：同一个源里同一个 id 只能留一条。 */
    val key: String get() = "$source:$galleryId"
}

/** 一个能吐出历史条目的源。夹具可以塞任意实现，生产用下面四个。 */
interface UnifiedHistorySource {
    val source: String

    /** 最多取最近 [limit] 条，按时间倒序。 */
    suspend fun entries(limit: Int): List<UnifiedHistoryEntry>
}

/**
 * E 站历史的读取 SQL。
 *
 * 放常量是为了让 hostTest 能用**同一条 SQL** 在真实 SQLite 夹具上核对——Room 的
 * `@Query` 在 JVM 单测里跑不起来，但 SQL 与映射是同一份，验的东西才作数。
 */
internal const val EH_HISTORY_SQL: String = """
    SELECT H.SITE AS SITE,
           H.GID AS GID,
           H.TIME AS TIME,
           IFNULL(P.PAGE, 0) AS PAGE,
           IFNULL(G.PAGES, 0) AS PAGES,
           G.TITLE AS TITLE,
           G.TOKEN AS TOKEN,
           G.THUMB AS THUMB,
           G.GID_TEXT AS GID_TEXT
    FROM HISTORY H
    JOIN GALLERIES G ON G.SITE = H.SITE AND G.GID = H.GID
    LEFT JOIN PROGRESS P ON P.SITE = H.SITE AND P.GID = H.GID
    ORDER BY H.TIME DESC, H.SITE ASC, H.GID DESC
    LIMIT ?
"""

/** [EH_HISTORY_SQL] 的一行。 */
data class UnifiedHistoryRow(
    val site: String,
    val gid: Long,
    val time: Long,
    val page: Int,
    val pages: Int,
    val title: String?,
    val token: String?,
    val thumb: String?,
    val gidText: String?,
)

/** 行 → 统一条目。[gallery] 留作扩展位：以后要从 GALLERIES 拿更多字段时不用改签名。 */
internal fun ehHistoryEntry(row: UnifiedHistoryRow): UnifiedHistoryEntry = UnifiedHistoryEntry(
    source = row.site,
    siteIndex = siteIndexOf(row.site),
    galleryId = row.gidText ?: row.gid.toString(),
    gid = row.gid,
    title = row.title.orEmpty(),
    page = row.page.coerceAtLeast(0),
    total = row.pages.coerceAtLeast(0),
    updatedAt = row.time,
    // E 站的 THUMB 是图片 key 不是完整 URL：单独给 key，UI 用 keyToUrl 拼。
    coverUrl = null,
    thumbKey = row.thumb?.takeIf { it.isNotBlank() },
    token = row.token,
)

internal fun nhentaiHistoryEntry(entry: NhentaiHistoryEntry): UnifiedHistoryEntry = UnifiedHistoryEntry(
    source = SiteKey.NHENTAI,
    siteIndex = Sites.NHENTAI,
    galleryId = entry.id.toString(),
    gid = entry.id,
    title = entry.title,
    page = entry.lastPage.coerceAtLeast(0),
    total = entry.pages.coerceAtLeast(0),
    updatedAt = entry.timestamp,
    coverUrl = entry.thumbnail.takeIf { it.isNotBlank() },
)

internal fun jmHistoryEntry(entry: JmHistoryEntry): UnifiedHistoryEntry = UnifiedHistoryEntry(
    source = SiteKey.JM,
    siteIndex = Sites.JM,
    galleryId = entry.albumId.toString(),
    gid = entry.albumId,
    title = entry.title,
    page = entry.lastPage.coerceAtLeast(0),
    total = entry.pages.coerceAtLeast(0),
    updatedAt = entry.timestamp,
    chapterId = entry.chapterId.takeIf { it > 0 }?.toString(),
)

internal fun picacgHistoryEntry(entry: PicacgHistoryEntry): UnifiedHistoryEntry = UnifiedHistoryEntry(
    source = SiteKey.PICACG,
    siteIndex = Sites.PICACG,
    galleryId = entry.id,
    gid = runCatching { PicacgId.toLongGid(entry.id) }.getOrDefault(0L),
    title = entry.title,
    page = entry.lastPage.coerceAtLeast(0),
    total = entry.pages.coerceAtLeast(0),
    updatedAt = entry.timestamp,
    chapterId = entry.chapter.takeIf { it.isNotBlank() },
)

/** [SiteKey] → app 的源序号。移到了 [Sites.indexOf]，两处聚合共用一份。 */
internal fun siteIndexOf(source: String): Int = Sites.indexOf(source)

/**
 * 合并 + 去重 + 过滤 + 排序 + 分页（纯函数）。
 *
 * 规则：
 * - [sources] 为 null 表示全要；给集合就只留这些源（集合里出现不存在的源不算错，直接少几条）；
 * - 去重按 [UnifiedHistoryEntry.key]，同一条留 [UnifiedHistoryEntry.updatedAt] 最大的那条
 *   （同一本可能被记过多次，例如 nhentai 打开详情和翻页各写一次）；
 * - 排序按 `updatedAt` 倒序；时间一样时用 `key` 兜底，保证**分页稳定**
 *   （不稳定排序会让第二页重复/漏条，这个坑在合并列表上一定会踩）；
 * - 分页在排序之后做，`offset` 超出长度返回空列表，不抛。
 */
internal fun mergeHistory(
    entries: List<UnifiedHistoryEntry>,
    sources: Set<String>?,
    offset: Int,
    limit: Int,
): List<UnifiedHistoryEntry> {
    val filtered = if (sources == null) entries else entries.filter { it.source in sources }
    val latest = LinkedHashMap<String, UnifiedHistoryEntry>(filtered.size)
    filtered.forEach { entry ->
        val existing = latest[entry.key]
        if (existing == null || entry.updatedAt > existing.updatedAt) latest[entry.key] = entry
    }
    val sorted = latest.values.sortedWith(
        compareByDescending<UnifiedHistoryEntry> { it.updatedAt }.thenBy { it.key },
    )
    if (limit <= 0) return emptyList()
    return sorted.drop(offset.coerceAtLeast(0)).take(limit)
}

/** 过滤 + 去重之后的总条数（分页总数用）。 */
internal fun historyCount(entries: List<UnifiedHistoryEntry>, sources: Set<String>?): Int {
    val filtered = if (sources == null) entries else entries.filter { it.source in sources }
    return filtered.map { it.key }.toSet().size
}

/**
 * 统一历史（只读）。
 *
 * 每源的读取都是独立的，一个源读失败（文件坏了、JSON 格式不对）只会少那几条，
 * **不会把整张列表拖崩**——合并页是用户的主入口，它不能因为一个源的历史文件写坏就白屏。
 */
object UnifiedHistory {
    /** 每个源默认最多取这么远。超过这个量的历史在合并页里也翻不到，属于合理上限。 */
    const val MAX_PER_SOURCE = 500

    /**
     * 最近的历史，按时间倒序。
     *
     * [sources] 给 `SiteKey` 字符串集合做过滤，null 表示全部。
     * 每个源先取 `offset + limit` 条再合并，保证跨源分页不丢条目。
     */
    suspend fun recent(
        offset: Int,
        limit: Int,
        sources: Set<String>? = null,
    ): List<UnifiedHistoryEntry> = recentFrom(defaultSources(), offset, limit, sources)

    /** 去重后的总条数。 */
    suspend fun count(sources: Set<String>? = null): Int = countFrom(defaultSources(), sources)

    internal suspend fun recentFrom(
        providers: List<UnifiedHistorySource>,
        offset: Int,
        limit: Int,
        sources: Set<String>? = null,
    ): List<UnifiedHistoryEntry> {
        if (limit <= 0) return emptyList()
        val want = (offset.coerceAtLeast(0) + limit).coerceAtMost(MAX_PER_SOURCE)
        val all = providers
            .filter { sources == null || it.source in sources }
            .flatMap { provider ->
                runCatching { provider.entries(want) }.getOrElse { error ->
                    AppLog.w(TAG, "读取 ${provider.source} 历史失败，跳过这个源", error)
                    emptyList()
                }
            }
        return mergeHistory(all, sources, offset, limit)
    }

    internal suspend fun countFrom(
        providers: List<UnifiedHistorySource>,
        sources: Set<String>? = null,
    ): Int {
        val all = providers
            .filter { sources == null || it.source in sources }
            .flatMap { provider -> runCatching { provider.entries(MAX_PER_SOURCE) }.getOrDefault(emptyList()) }
        return historyCount(all, sources)
    }

    internal fun defaultSources(): List<UnifiedHistorySource> = listOf(
        EhHistorySource,
        JsonHistorySource.nhentai(),
        JsonHistorySource.jm(),
        JsonHistorySource.picacg(),
    )
}

/** E 站（Room）。查询走 [EH_HISTORY_SQL]，一次 JOIN 拿全，不做 N+1。 */
internal object EhHistorySource : UnifiedHistorySource {
    override val source = SiteKey.EH

    override suspend fun entries(limit: Int): List<UnifiedHistoryEntry> = withContext(Dispatchers.IO) {
        EhDB.unifiedHistoryRows(limit).map(::ehHistoryEntry)
    }
}

/**
 * 三家 JSON 历史的读取。
 *
 * 为什么不复用各自的单例：单例把状态放在内存里（`entries: StateFlow`），
 * 没 `load()` 过就是空的；聚合层不该依赖「那边刚好加载过」，直接读文件更稳，
 * 也方便单测拿临时目录喂假数据。
 */
internal class JsonHistorySource(
    private val file: File,
    override val source: String,
    private val decode: (File) -> List<UnifiedHistoryEntry>,
) : UnifiedHistorySource {
    override suspend fun entries(limit: Int): List<UnifiedHistoryEntry> = withContext(Dispatchers.IO) {
        decode(file)
            .sortedByDescending { it.updatedAt }
            .take(limit.coerceAtLeast(0))
    }

    companion object {
        fun nhentai(): JsonHistorySource = JsonHistorySource(nhentaiHistoryFile(), SiteKey.NHENTAI, ::readNhentaiHistory)
        fun jm(): JsonHistorySource = JsonHistorySource(jmHistoryFile(), SiteKey.JM, ::readJmHistory)
        fun picacg(): JsonHistorySource = JsonHistorySource(picacgHistoryFile(), SiteKey.PICACG, ::readPicacgHistory)
    }
}

private val historyJson = Json { ignoreUnknownKeys = true }

internal fun nhentaiHistoryFile(): File = File(appCtx.filesDir, "nhentai/history.json")
internal fun jmHistoryFile(): File = File(appCtx.filesDir, "jm/history.json")
internal fun picacgHistoryFile(): File = File(appCtx.filesDir, "picacg/history.json")

internal fun readNhentaiHistory(file: File): List<UnifiedHistoryEntry> = readHistoryFile(file) { historyJson.decodeFromString<List<NhentaiHistoryEntry>>(it).map(::nhentaiHistoryEntry) }

internal fun readJmHistory(file: File): List<UnifiedHistoryEntry> = readHistoryFile(file) { historyJson.decodeFromString<List<JmHistoryEntry>>(it).map(::jmHistoryEntry) }

internal fun readPicacgHistory(file: File): List<UnifiedHistoryEntry> = readHistoryFile(file) { historyJson.decodeFromString<List<PicacgHistoryEntry>>(it).map(::picacgHistoryEntry) }

/** 读一份历史 JSON；文件不存在 / 内容坏掉都返回空，不让一个源拖垮合并页。 */
internal inline fun readHistoryFile(file: File, decode: (String) -> List<UnifiedHistoryEntry>): List<UnifiedHistoryEntry> {
    if (!file.isFile) return emptyList()
    return runCatching { decode(file.readText()) }
        .onFailure { AppLog.w(TAG, "历史文件读失败，按空处理：${file.name}", it) }
        .getOrDefault(emptyList())
}
