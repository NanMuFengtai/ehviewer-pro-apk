package com.hippo.ehviewer.ui.screen.related

import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryDetail
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.CancellationException

private const val TAG = "EhRelated"

/**
 * E 站相关推荐：拿画师 / 标签当搜索词走列表接口，取前几条。
 *
 * E 站没有官方 related 接口，这是现有能力里最接近的近似。
 */
object EhRelatedLoader {
    private val cache = RelatedCache<BaseGalleryInfo>()

    suspend fun load(detail: GalleryDetail, limit: Int = RELATED_LIMIT): List<BaseGalleryInfo> {
        val key = "eh:${detail.gid}"
        cache.get(key)?.let { return it }
        return try {
            val terms = ehRelatedSearchTerms(detail.tagGroups)
            if (terms.isEmpty()) {
                cache.putSuccess(key, emptyList())
                return emptyList()
            }
            val batches = ArrayList<List<BaseGalleryInfo>>()
            for (term in terms) {
                val url = ListUrlBuilder(mode = ListUrlBuilder.MODE_TAG, keyword = term).build()
                val result = withIOContext { EhEngine.getGalleryList(url) }
                val list = result.galleryInfoList
                if (list.isEmpty()) continue
                batches += list
                // 已经够两倍候选就够挑的了，别再打第二个接口
                if (batches.sumOf { it.size } >= limit * 2) break
            }
            val refs = batches.map { batch -> batch.map { RelatedRef(it.gid, it.title.orEmpty()) } }
            val picked = selectRelatedCandidates(detail.gid, refs, limit)
            val byId = batches.flatten().associateBy { it.gid }
            val items = picked.mapNotNull { byId[it.id] }
            cache.putSuccess(key, items)
            AppLog.i(TAG, "related for ${detail.gid}: ${items.size} (terms=$terms)")
            items
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.w(TAG, "related for ${detail.gid} failed", e)
            cache.putFailure(key)
            emptyList()
        }
    }
}
