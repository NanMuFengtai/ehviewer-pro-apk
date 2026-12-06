package com.hippo.ehviewer.hitomi

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.hitomi.HitomiSource
import com.hippo.ehviewer.Settings

/**
 * hitomi 源的单例。
 *
 * 设置里的静态域名变了就重建一个（域名发现失败时的兜底），
 * 其余情况复用同一个实例，内存缓存（画廊 24h、gg.js 10min、索引节点）才能生效。
 */
object HitomiRepository {
    private val lock = Any()

    @Volatile
    private var cached: HitomiSource? = null

    @Volatile
    private var cachedDomain: String? = null

    fun source(): HitomiSource {
        val domain = Settings.hitomiDomain.value.trim().ifBlank { null }
        val current = cached
        if (current != null && domain == cachedDomain) return current
        return synchronized(lock) {
            val again = cached
            if (again != null && domain == cachedDomain) {
                again
            } else {
                HitomiSource(HitomiHttp, fallbackDomain = domain).also {
                    cached = it
                    cachedDomain = domain
                }
            }
        }
    }

    /** 详情；[refreshImages] 会先清掉 gg.js，让图片 URL 按新域名映射重算。 */
    suspend fun detail(id: String, refreshImages: Boolean = false): SourceGalleryDetail {
        val source = source()
        if (refreshImages) source.invalidateImageHosts()
        return source.detail(id)
    }
}

/** [SourceException] → 给用户看的一句话。 */
fun hitomiErrorText(error: Throwable): String = when (error) {
    is SourceException.Network -> "网络连接失败，hitomi 需要代理或 VPN"
    is SourceException.Http -> when (error.status) {
        403, 503 -> "被 Cloudflare 拦了（HTTP ${error.status}），检查代理/VPN"
        404, 410 -> "内容不存在或已删除"
        else -> "服务器返回 HTTP ${error.status}"
    }
    is SourceException.NotFound -> "内容不存在或已删除"
    is SourceException.RateLimited -> "请求太频繁，稍后重试"
    is SourceException.Parse -> "解析失败，hitomi 可能改版了"
    is SourceException.Unsupported -> {
        // 源自己带了说明（「不支持的语言代码 chine」）就直接用，别降级成笼统的一句
        error.message?.takeIf { !it.startsWith("Unsupported") } ?: "hitomi 不支持这个操作"
    }
    is SourceException.Unauthorized -> "需要登录（hitomi 没有账号体系）"
    else -> error.message ?: error.javaClass.simpleName
}
