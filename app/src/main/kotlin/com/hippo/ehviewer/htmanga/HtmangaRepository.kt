package com.hippo.ehviewer.htmanga

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.SourcePage
import com.ehviewer.core.source.SourceQuery
import com.ehviewer.core.source.htmanga.HtmangaEndpoints
import com.ehviewer.core.source.htmanga.HtmangaSource
import com.hippo.ehviewer.Settings

/**
 * 绅士漫画源的单例。
 *
 * 域名允许用户覆盖（站点有备用镜像），设置变了就重建实例；HTML 源没有内存缓存，
 * 重建的代价很小。
 */
object HtmangaRepository {
    private val lock = Any()

    @Volatile
    private var cached: HtmangaSource? = null

    @Volatile
    private var cachedBaseUrl: String? = null

    fun source(): HtmangaSource {
        val baseUrl = Settings.htmangaBaseUrl.value.trim().ifBlank { HtmangaEndpoints.DEFAULT_BASE_URL }
        val current = cached
        if (current != null && baseUrl == cachedBaseUrl) return current
        return synchronized(lock) {
            val again = cached
            if (again != null && baseUrl == cachedBaseUrl) {
                again
            } else {
                HtmangaSource(HtmangaHttp, baseUrl).also {
                    cached = it
                    cachedBaseUrl = baseUrl
                }
            }
        }
    }

    suspend fun list(query: SourceQuery): SourcePage = source().list(query)

    /** 详情（含整本图片表）。注意图片 URL 的 verify 签名按天有效，别缓存跨天。 */
    suspend fun detail(id: String): SourceGalleryDetail = source().detail(id)

    /** 详情页「看過这本的人也看了」只有 id，UI 要展示还得单独拉，先不做。 */
    suspend fun related(ids: List<String>, limit: Int = 8): List<SourceGallery> = ids
        .take(limit)
        .mapNotNull { id -> runCatching { source().detail(id).gallery }.getOrNull() }
}

/** [SourceException] → 给用户看的一句话。 */
fun htmangaErrorText(error: Throwable): String = when (error) {
    is SourceException.Network -> "网络连接失败，wnacg 可能需要代理"
    is SourceException.Http -> when (error.status) {
        403, 503 -> "被站点拦了（HTTP ${error.status}），试试换镜像域名或开代理"
        404, 410 -> "内容不存在或已删除"
        else -> "服务器返回 HTTP ${error.status}"
    }
    is SourceException.NotFound -> "内容不存在或已删除"
    is SourceException.RateLimited -> "请求太频繁，稍后重试"
    is SourceException.Parse -> error.message ?: "解析失败，wnacg 可能改版了"
    is SourceException.Unsupported -> error.message ?: "绅士漫画不支持这个操作"
    is SourceException.Unauthorized -> "需要登录"
    else -> error.message ?: error.javaClass.simpleName
}
