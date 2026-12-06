package com.hippo.ehviewer.ui.screen.related

import com.hippo.ehviewer.nhentai.NhentaiApi
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.CancellationException

private const val TAG = "NhentaiRelated"

/**
 * nhentai 相关推荐：详情 JSON 没有 related 字段，用画师 / 最热门标签走 tagged 接口。
 */
object NhentaiRelatedLoader {
    private val cache = RelatedCache<NhentaiApi.GalleryItem>()

    suspend fun load(detail: NhentaiApi.Detail, limit: Int = RELATED_LIMIT): List<NhentaiApi.GalleryItem> {
        val key = "nhentai:${detail.id}"
        cache.get(key)?.let { return it }
        return try {
            val tag = nhentaiRelatedTag(detail.tags)
            if (tag == null) {
                cache.putSuccess(key, emptyList())
                return emptyList()
            }
            val page = NhentaiApi.tagged(tag.id, page = 1)
            val refs = page.result.map { RelatedRef(it.id, it.title) }
            val picked = selectRelatedCandidates(detail.id, listOf(refs), limit)
            val byId = page.result.associateBy { it.id }
            val items = picked.mapNotNull { byId[it.id] }
            cache.putSuccess(key, items)
            AppLog.i(TAG, "related for ${detail.id}: ${items.size} (tag=${tag.name})")
            items
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.w(TAG, "related for ${detail.id} failed", e)
            cache.putFailure(key)
            emptyList()
        }
    }
}
