package com.hippo.ehviewer.ios.source

import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.SourceId
import kotlinx.coroutines.CancellationException
import kotlin.time.Clock

/** 相关推荐一行最多放几张卡（和 Android 的 RELATED_LIMIT 一致）。 */
const val RELATED_LIMIT = 8

/** E 站列表项 → 相关推荐卡片。 */
private fun EhGalleryItem.toListEntry(): ListEntry = ListEntry(
    id = gid,
    token = token,
    title = title,
    thumb = thumbUrl,
    pages = pages,
    meta = uploader.orEmpty(),
    category = category,
    language = titleJpn,
)

/**
 * 这些标签组搜出来的「相关」基本等于全站，别用来凑数。
 * 口径和 Android `RelatedGalleries.kt` 的 skippedNamespaces 一致。
 */
private val skippedNamespaces = setOf("language", "temp", "reclass", "other", "mixed")

/**
 * E 站：从标签组里挑搜索词，画师优先级最高，其次第一个普通标签组。
 *
 * 返回 `namespace:tag`（和详情页点标签进列表是同一种关键词），最多两个。
 * 纯函数，和 Android 的 `ehRelatedSearchTerms` 一一对应。
 */
fun ehRelatedSearchTerms(groups: List<Pair<String, List<EhTag>>>): List<String> {
    val artistGroup = groups.firstOrNull { (ns, _) ->
        ns == "artist" || ns == "cosplayer"
    }
    val tagGroup = groups.firstOrNull { (ns, _) ->
        ns !in skippedNamespaces && ns != "artist" && ns != "cosplayer"
    }
    return buildList {
        artistGroup?.second?.firstOrNull()?.let { add("${artistGroup.first}:${it.name}") }
        tagGroup?.second?.firstOrNull()?.let { add("${tagGroup.first}:${it.name}") }
    }
}

/**
 * nhentai：详情里没有 related 字段，用同标签搜。
 * 画师标签最像，其次收藏数最高的普通 tag。
 */
fun nhentaiRelatedTag(tags: List<NhentaiApi.Tag>): NhentaiApi.Tag? =
    tags.firstOrNull { it.type == "artist" }
        ?: tags.filter { it.type == "tag" }.maxByOrNull { it.count }

/**
 * 合并多批候选：排除当前本、按 id 去重（先到先得）、按顺序截断到 [limit]。
 */
fun selectRelatedCandidates(
    currentId: Long,
    batches: List<List<ListEntry>>,
    limit: Int = RELATED_LIMIT,
): List<ListEntry> {
    val seen = HashSet<Long>()
    seen.add(currentId)
    val picked = ArrayList<ListEntry>(limit)
    for (batch in batches) {
        for (item in batch) {
            if (!seen.add(item.id)) continue
            picked.add(item)
            if (picked.size >= limit) return picked
        }
    }
    return picked
}

/**
 * 相关推荐的小缓存。
 *
 * 同一本 10 分钟内不重复请求；失败只记 30 秒，免得反复回详情页一直打接口。
 * [get] 返回 null 表示没请求过；返回空列表表示「已确认没有 / 刚失败过」，静默不显示。
 */
class RelatedCache(
    private val successTtlMs: Long = 10 * 60_000L,
    private val failureTtlMs: Long = 30_000L,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private data class Entry(val items: List<ListEntry>, val expiresAt: Long)

    private val map = HashMap<String, Entry>()

    fun get(key: String): List<ListEntry>? {
        val entry = map[key] ?: return null
        if (entry.expiresAt < now()) {
            map.remove(key)
            return null
        }
        return entry.items
    }

    fun putSuccess(key: String, items: List<ListEntry>) {
        map[key] = Entry(items, now() + successTtlMs)
    }

    fun putFailure(key: String) {
        map[key] = Entry(emptyList(), now() + failureTtlMs)
    }
}

/**
 * iOS 的相关推荐加载器。
 *
 * 数据来源和 Android 一样是「用现有列表能力近似」：
 * - E 站：从详情标签里挑画师/首个普通标签，走 `f_search=namespace:tag`
 * - nhentai：画师标签（没有就收藏最高的 tag），走 `/api/v2/galleries/tagged`
 *
 * 失败一律静默返回空列表（主内容不受影响、不弹错），这是书虫定的取舍，iOS 照做。
 */
object IosRelated {
    private val cache = RelatedCache()

    /**
     * hitomi：core 的详情里已经带 `relatedIds`（`galleries/{id}.js` 的 `related` 字段），
     * 逐个取详情拿封面和标题；单个取不到就跳过，不因为一条失败丢掉整行。
     *
     * 8 条详情是 8 次 `galleries/{id}.js`（单条 2–30KB），顺序取、单条失败即跳过；
     * 结果按本缓存 10 分钟，和 E 站/nhentai 共用同一套 [RelatedCache]。
     */
    suspend fun loadHitomi(detail: SourceGalleryDetail): List<ListEntry> {
        val key = "hitomi:${detail.gallery.id}"
        cache.get(key)?.let { return it }
        return try {
            val ids = detail.relatedIds
                .distinct()
                .filter { it != detail.gallery.id }
                .take(RELATED_LIMIT)
            if (ids.isEmpty()) {
                cache.putSuccess(key, emptyList())
                return emptyList()
            }
            val items = ArrayList<ListEntry>(ids.size)
            for (id in ids) {
                val one = runCatching { CoreSources.detail(SourceId.HITOMI, id) }.getOrNull() ?: continue
                items += one.gallery.toListEntry()
            }
            val picked = selectRelatedCandidates(detail.gallery.id.toLongOrNull() ?: -1L, listOf(items))
            cache.putSuccess(key, picked)
            picked
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            cache.putFailure(key)
            emptyList()
        }
    }

    /**
     * 绅士漫画：core 的 `HtmangaSource.detail` 已经把详情页底部「看過這本的人也看了」
     * （`a.ar_item`）解析成 `relatedIds`，这里逐个取详情补封面和标题。
     *
     * 代价要知道：wnacg 没有「列表项」接口，一本的相关推荐要两次请求
     * （详情页 + 图片页）；8 条就是 16 次。所以顺序取、单条失败即跳过，
     * 结果按本缓存 10 分钟，同一本反复进出详情页不会重复打。
     * 少于 8 条不再补——宁可少几张，也不拿标签去猜全站。
     */
    suspend fun loadHtmanga(detail: SourceGalleryDetail): List<ListEntry> {
        val key = "htmanga:${detail.gallery.id}"
        cache.get(key)?.let { return it }
        return try {
            val ids = detail.relatedIds
                .distinct()
                .filter { it != detail.gallery.id }
                .take(RELATED_LIMIT)
            if (ids.isEmpty()) {
                cache.putSuccess(key, emptyList())
                return emptyList()
            }
            val items = ArrayList<ListEntry>(ids.size)
            for (id in ids) {
                val one = runCatching { CoreSources.detail(SourceId.HTMANGA, id) }.getOrNull() ?: continue
                items += one.gallery.toListEntry()
            }
            val picked = selectRelatedCandidates(detail.gallery.id.toLongOrNull() ?: -1L, listOf(items))
            cache.putSuccess(key, picked)
            picked
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            cache.putFailure(key)
            emptyList()
        }
    }

    suspend fun loadEh(detail: EhDetail): List<ListEntry> {
        val key = "eh:${detail.item.gid}"
        cache.get(key)?.let { return it }
        return try {
            val terms = ehRelatedSearchTerms(detail.tagGroups)
            if (terms.isEmpty()) {
                cache.putSuccess(key, emptyList())
                return emptyList()
            }
            val batches = ArrayList<List<ListEntry>>()
            for (term in terms) {
                val result = EhSource.list(page = 0, query = term)
                val items = result.items.map { it.toListEntry() }
                if (items.isNotEmpty()) batches += items
                // 候选够两倍就不用再打第二个接口
                if (batches.sumOf { it.size } >= RELATED_LIMIT * 2) break
            }
            val picked = selectRelatedCandidates(detail.item.gid, batches)
            cache.putSuccess(key, picked)
            picked
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            cache.putFailure(key)
            emptyList()
        }
    }

    suspend fun loadNhentai(detail: NhentaiApi.Detail): List<ListEntry> {
        val key = "nh:${detail.id}"
        cache.get(key)?.let { return it }
        return try {
            val tag = nhentaiRelatedTag(detail.tags)
            if (tag == null) {
                cache.putSuccess(key, emptyList())
                return emptyList()
            }
            NhentaiCdn.refresh()
            // nhentai v2 的分页是 1-based（列表页那边也是传 target + 1），传 0 会拿到空结果
            val page = NhentaiApi.tagged(tagId = tag.id, page = 1)
            val items = page.result.map { g ->
                ListEntry(
                    id = g.id,
                    token = "",
                    title = g.title,
                    thumb = NhentaiCdn.thumb(g.thumbnail),
                    pages = g.num_pages,
                    meta = "${g.num_favorites} 收藏",
                )
            }
            val picked = selectRelatedCandidates(detail.id, listOf(items))
            cache.putSuccess(key, picked)
            picked
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            cache.putFailure(key)
            emptyList()
        }
    }
}
