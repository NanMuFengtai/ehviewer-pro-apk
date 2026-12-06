package com.hippo.ehviewer.ios.source

import com.ehviewer.core.source.Source
import com.ehviewer.core.source.SourceCapability
import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.SourcePage
import com.ehviewer.core.source.SourceQuery
import com.ehviewer.core.source.SourceTag

/**
 * core 源在 iOS 侧的注册表。
 *
 * 为什么要这一层：core 的 `Source` 实现（hitomi 由渔夫写在
 * `core/common/.../source/hitomi/`）和 iOS 的 UI 是两套模块，UI 不能直接 new
 * 一个具体的 HitomiSource 类来做类型依赖，否则 core 每加一个源 iOS 都要改编译。
 * 这里只存 `Source` 接口实例，UI 按 [SourceId] 取。
 *
 * 安装点在 iosMain 的 [IosSources.install]，命令式调用，方便以后按设置项动态装/卸。
 */
object CoreSources {
    private val installed = mutableMapOf<SourceId, Source>()

    fun install(source: Source) {
        installed[source.id] = source
    }

    fun uninstall(id: SourceId) {
        installed.remove(id)
    }

    fun get(id: SourceId): Source? = installed[id]

    fun has(id: SourceId): Boolean = installed.containsKey(id)

    /** 已接入的源。 */
    fun ids(): List<SourceId> = installed.keys.toList()

    suspend fun list(id: SourceId, query: SourceQuery): SourcePage = sourceOrThrow(id).list(query)

    suspend fun detail(id: SourceId, galleryId: String): SourceGalleryDetail =
        sourceOrThrow(id).detail(galleryId)

    /**
     * 多话源（picacg）按话取详情。
     *
     * [chapter] 是 `SourceChapter.id`，null 取默认话（第一话）；
     * [includeRelated] 传 false 时不额外拉相关推荐（批量下载逐话取页用）。
     */
    suspend fun detail(
        id: SourceId,
        galleryId: String,
        chapter: String?,
        includeRelated: Boolean = true,
    ): SourceGalleryDetail = sourceOrThrow(id).detail(galleryId, chapter, includeRelated)

    private fun sourceOrThrow(id: SourceId): Source =
        installed[id] ?: throw SourceException.Unsupported(SourceCapability.LATEST)
}

/**
 * core 模型 → iOS 列表形状。
 *
 * [ListEntry] 是 E/N/禁三个站共用的老结构，这里不改它的字段语义，只补两个可选字段：
 * - [ListEntry.token] 装 core 的字符串 id（hitomi 是数字字符串，E 站是 token）
 * - [ListEntry.thumbHeaders] 装封面必须带的头（hitomi 没有 Referer 直接 404）
 */
fun SourceGallery.toListEntry(): ListEntry = ListEntry(
    id = id.toLongOrNull() ?: 0L,
    token = id,
    title = title,
    thumb = cover?.primaryUrl.orEmpty(),
    pages = pageCount,
    meta = subtitle.orEmpty(),
    language = language,
    thumbHeaders = cover?.headers.orEmpty(),
)

/** core 的标签按 namespace 分组给 UI；空 namespace 归到 `tag`。 */
fun List<SourceTag>.groupByNamespace(): List<Pair<String, List<SourceTag>>> =
    groupBy { it.namespace.ifBlank { "tag" } }
        .map { (ns, tags) -> ns to tags }
        .sortedBy { it.first }

/**
 * [SourceException] → iOS 上给用户看的一句话。
 *
 * 文案里把「怎么办」写清楚，尤其 403：iOS 没有系统代理设置，用户第一反应会是
 * 「App 坏了」，其实是线路被 Cloudflare 拦了。
 */
fun SourceException.userMessage(): String = when (this) {
    is SourceException.Network ->
        "连不上：${message ?: "网络不可达"}。iOS 需要在 VPN/代理里放行 hitomi 域名"

    is SourceException.Http -> when (status) {
        403, 503 -> "被站点拦了（HTTP $status），换条线路或被墙的代理再试"
        404 -> "资源不存在（HTTP 404）"
        429 -> "请求太频繁（HTTP 429），过一会儿再试"
        else -> "服务器返回 HTTP $status"
    }

    is SourceException.Parse -> "站点数据格式变了，暂时解析不了"
    is SourceException.NotFound -> "资源不存在：$what"
    is SourceException.RateLimited -> "请求太频繁，${retryAfterSeconds ?: 3} 秒后再试"
    is SourceException.Unauthorized ->
        // core 的源会带具体原因（picacg：「哔咔需要登录后才能浏览…」），别把它吞成「需要登录」
        message?.takeIf { it.isNotBlank() } ?: "需要登录"
    is SourceException.Unsupported -> "这个源不支持该操作（$capability）"
}

/** 列表/详情里翻页用的模式，UI 三处（最新、热门、搜索）公用。 */
