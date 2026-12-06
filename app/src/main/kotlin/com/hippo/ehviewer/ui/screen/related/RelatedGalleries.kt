package com.hippo.ehviewer.ui.screen.related

import com.ehviewer.core.model.GalleryTagGroup
import com.ehviewer.core.model.TagNamespace
import com.hippo.ehviewer.nhentai.NhentaiApi
import java.util.concurrent.ConcurrentHashMap

/** 相关推荐一行最多放几张卡。 */
const val RELATED_LIMIT = 8

/** 相关推荐里的一条。纯逻辑只认 id 和标题，封面交给各站点自己的 UI。 */
data class RelatedRef(val id: Long, val title: String)

// 这些标签组搜出来的「相关」基本等于全站，别用来凑数
private val skippedNamespaces = setOf(
    TagNamespace.Language,
    TagNamespace.Temp,
    TagNamespace.Reclass,
    TagNamespace.Other,
    TagNamespace.Mixed,
)

/**
 * E 站：从标签组里挑搜索词，画师优先，其次第一个普通标签组。
 *
 * 返回 "namespace:tag" 形式（和详情页点标签进列表用的是同一种关键词），最多两个。
 */
fun ehRelatedSearchTerms(tagGroups: List<GalleryTagGroup>): List<String> {
    val artistGroup = tagGroups.firstOrNull {
        it.namespace == TagNamespace.Artist || it.namespace == TagNamespace.Cosplayer
    }
    val tagGroup = tagGroups.firstOrNull {
        it.namespace !in skippedNamespaces &&
            it.namespace != TagNamespace.Artist &&
            it.namespace != TagNamespace.Cosplayer
    }
    return buildList {
        artistGroup?.tags?.firstOrNull()?.let { add("${artistGroup.namespace.value}:${it.text}") }
        tagGroup?.tags?.firstOrNull()?.let { add("${tagGroup.namespace.value}:${it.text}") }
    }
}

/**
 * nhentai：详情 JSON 里没有 related 字段，用同标签搜。
 * 画师标签最像，其次收藏数最高的普通 tag。
 */
fun nhentaiRelatedTag(tags: List<NhentaiApi.Tag>): NhentaiApi.Tag? = tags.firstOrNull { it.type == "artist" }
    ?: tags.filter { it.type == "tag" }.maxByOrNull { it.count }

/**
 * 合并多批候选：排除当前本、按 id 去重（先到先得）、按顺序截断到 [limit]。
 */
fun selectRelatedCandidates(
    currentId: Long,
    batches: List<List<RelatedRef>>,
    limit: Int = RELATED_LIMIT,
): List<RelatedRef> {
    val seen = HashSet<Long>()
    seen.add(currentId)
    val picked = ArrayList<RelatedRef>(limit)
    for (batch in batches) {
        for (ref in batch) {
            if (!seen.add(ref.id)) continue
            picked.add(ref)
            if (picked.size >= limit) return picked
        }
    }
    return picked
}

/**
 * 相关推荐的小缓存。
 *
 * 同一个本 10 分钟内不重复请求；失败只记 30 秒，免得用户反复回到详情页时一直打接口。
 * [get] 返回 null 表示该请求了；返回空列表表示「已经确认没有 / 刚失败过」，静默不显示。
 */
class RelatedCache<T>(
    private val successTtlMs: Long = 10 * 60_000L,
    private val failureTtlMs: Long = 30_000L,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class Entry<T>(val at: Long, val items: List<T>, val failed: Boolean)

    private val entries = ConcurrentHashMap<String, Entry<T>>()

    fun get(key: String): List<T>? {
        val entry = entries[key] ?: return null
        val ttl = if (entry.failed) failureTtlMs else successTtlMs
        return entry.items.takeIf { now() - entry.at <= ttl }
    }

    fun putSuccess(key: String, items: List<T>) {
        entries[key] = Entry(now(), items, failed = false)
    }

    fun putFailure(key: String) {
        entries[key] = Entry(now(), emptyList(), failed = true)
    }

    fun clear() = entries.clear()

    val size: Int
        get() = entries.size
}
