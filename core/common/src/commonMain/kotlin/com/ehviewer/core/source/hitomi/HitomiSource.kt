package com.ehviewer.core.source.hitomi

import com.ehviewer.core.source.QueryMode
import com.ehviewer.core.source.Source
import com.ehviewer.core.source.SourceCapability
import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.SourceImage
import com.ehviewer.core.source.SourcePage
import com.ehviewer.core.source.SourceQuery
import com.ehviewer.core.source.SourceTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * hitomi 内容源。
 *
 * 列表走 nozomi 索引（最新/热门）或 b-tree 索引（搜索/标签/相关），
 * 详情一次拿全 `galleries/{id}.js`，图片按 `gg.js` 的域名映射拼 webp 地址。
 *
 * 所有入口都只抛 [SourceException]，调用方（Android/iOS UI）不用区分 IO/JSON 异常。
 */
class HitomiSource(
    http: SourceHttp,
    fallbackDomain: String? = null,
    private val defaultLanguage: String = "all",
) : Source {

    internal val api = HitomiApi(http = http, fallbackDomain = fallbackDomain)

    override val id: SourceId = SourceId.HITOMI

    override val capabilities: Set<SourceCapability> = setOf(
        SourceCapability.LATEST,
        SourceCapability.POPULAR,
        SourceCapability.SEARCH,
        SourceCapability.TAG_BROWSE,
        SourceCapability.RELATED,
    )

    override suspend fun list(query: SourceQuery): SourcePage = guard {
        val language = HitomiEndpoints.normalizeLanguage(
            query.language.ifBlank { defaultLanguage },
        )
        val pageSize = query.pageSize
        val domain = api.domain()
        when (query.mode) {
            QueryMode.LATEST -> {
                val page = api.nozomiPage(HitomiEndpoints.indexNozomi(domain, language), query.page, pageSize)
                buildPage(page.ids, page.hasMore, domain, query.page)
            }

            QueryMode.POPULAR -> {
                val period = query.period.name.lowercase()
                val url = HitomiEndpoints.popularNozomi(domain, period, language)
                val page = api.nozomiPage(url, query.page, pageSize)
                buildPage(page.ids, page.hasMore, domain, query.page)
            }

            QueryMode.SEARCH -> {
                if (query.text.isBlank()) {
                    SourcePage(emptyList(), query.page, hasMore = false)
                } else {
                    val ids = index().search(query.text, language)
                    buildPage(slice(ids, query.page, pageSize), (query.page + 1) * pageSize < ids.size, domain, query.page)
                }
            }

            QueryMode.TAGS -> {
                val ids = tagIds(query.tags, language)
                buildPage(slice(ids, query.page, pageSize), (query.page + 1) * pageSize < ids.size, domain, query.page)
            }
            QueryMode.RELATED -> {
                val relatedId = query.relatedTo?.toLongOrNull()
                    ?: throw SourceException.Parse("hitomi 相关推荐缺少源 id")
                val ids = api.gallery(relatedId).related
                buildPage(slice(ids, query.page, pageSize), (query.page + 1) * pageSize < ids.size, domain, query.page)
            }

            QueryMode.RANDOM -> throw SourceException.Unsupported(SourceCapability.RANDOM)
        }
    }

    override suspend fun detail(id: String): SourceGalleryDetail = guard {
        val galleryId = id.trim().toLongOrNull()
            ?: throw SourceException.Parse("hitomi 画廊 id 不是数字：${id.take(40)}")
        val model = api.gallery(galleryId)
        val domain = api.domain()
        val gg = api.gg()
        val headers = HitomiEndpoints.imageHeaders()
        SourceGalleryDetail(
            gallery = model.toCard(domain, gg),
            pages = model.files.map { file ->
                SourceImage(
                    urls = listOf(HitomiImages.pageUrl(domain, gg, file.hash)),
                    headers = headers,
                    width = file.width,
                    height = file.height,
                    mimeType = "image/webp",
                )
            },
            artists = model.artists,
            groups = model.groups,
            parodies = model.parodies,
            characters = model.characters,
            relatedIds = model.related.map { it.toString() },
        )
    }

    /** 阅读器用的单页地址；图片 404 时先 [invalidateImageHosts] 再重新取。 */
    suspend fun pageUrls(hash: String, thumbnail: Boolean = false): List<String> = guard {
        val domain = api.domain()
        if (thumbnail) {
            listOf(HitomiImages.thumbUrl(domain, hash))
        } else {
            listOf(HitomiImages.pageUrl(domain, api.gg(), hash))
        }
    }

    /** 清掉 gg.js 缓存，让下一次取图重新发现 w1/w2 与路径前缀。 */
    suspend fun invalidateImageHosts() {
        api.invalidateImages()
    }

    private suspend fun buildPage(
        ids: List<Long>,
        hasMore: Boolean,
        domain: String,
        page: Int,
    ): SourcePage {
        val gg = try {
            api.gg()
        } catch (e: CancellationException) {
            throw e
        } catch (_: SourceException) {
            // 拉不到 gg.js 时列表照常出，只是封面为空，进详情再重试
            null
        }
        val galleries = hydrate(ids, domain, gg)
        return SourcePage(galleries = galleries, page = page, hasMore = hasMore)
    }

    private suspend fun hydrate(ids: List<Long>, domain: String, gg: HitomiGg?): List<SourceGallery> =
        coroutineScope {
            val semaphore = Semaphore(HYDRATE_CONCURRENCY)
            ids.map { galleryId ->
                async {
                    semaphore.withPermit {
                        try {
                            api.gallery(galleryId).toCard(domain, gg)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: SourceException) {
                            // 单本被删/解析不了，不影响整页
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }

    /** 标签浏览：单个标签直接查，多个标签取交集。 */
    private suspend fun tagIds(tags: List<SourceTag>, language: String): List<Long> {
        if (tags.isEmpty()) return emptyList()
        val index = index()
        var result: List<Long>? = null
        for (tag in tags) {
            val name = tag.name.trim()
            if (name.isEmpty()) continue
            val term = if (tag.namespace.isBlank() || tag.namespace == "tag") {
                name
            } else {
                "${tag.namespace}:$name"
            }
            val ids = index.idsForTerm(term, language)
            val current = result
            result = if (current == null) ids else current.intersectSorted(ids)
            if (result.isEmpty()) break
        }
        return (result ?: emptyList()).sortedDescending()
    }

    private val indexRef: HitomiIndex by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { HitomiIndex(api) }

    private fun index(): HitomiIndex = indexRef

    private fun slice(ids: List<Long>, page: Int, pageSize: Int): List<Long> {
        val from = page * pageSize
        if (from >= ids.size) return emptyList()
        return ids.subList(from, minOf(from + pageSize, ids.size))
    }

    private fun List<Long>.intersectSorted(other: List<Long>): List<Long> {
        val result = ArrayList<Long>(minOf(size, other.size))
        var i = 0
        var j = 0
        while (i < size && j < other.size) {
            val x = this[i]
            val y = other[j]
            when {
                x < y -> i++
                x > y -> j++
                else -> {
                    result.add(x)
                    i++
                    j++
                }
            }
        }
        return result
    }

    private fun HitomiGallery.toCard(domain: String, gg: HitomiGg?): SourceGallery {
        val first = files.firstOrNull()
        val cover = if (first != null && gg != null) {
            SourceImage(
                urls = listOf(HitomiImages.thumbUrl(domain, first.hash)),
                headers = HitomiEndpoints.imageHeaders(),
                width = first.width,
                height = first.height,
                mimeType = "image/webp",
            )
        } else {
            null
        }
        return SourceGallery(
            source = SourceId.HITOMI,
            id = id.toString(),
            title = title.ifBlank { "#$id" },
            subtitle = artists.joinToString(" / ").takeIf { it.isNotBlank() },
            cover = cover,
            pageCount = files.size,
            language = language,
            publishedAt = publishedAt,
            tags = tags,
            kind = kind,
            hasVideo = hasVideo,
        )
    }

    private suspend fun <T> guard(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: SourceException) {
        throw e
    } catch (e: Throwable) {
        throw SourceException.Network(e.message ?: "hitomi 请求失败", e)
    }

    private companion object {
        const val HYDRATE_CONCURRENCY = 6
    }
}
