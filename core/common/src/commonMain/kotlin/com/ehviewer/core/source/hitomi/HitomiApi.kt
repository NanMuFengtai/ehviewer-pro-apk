package com.ehviewer.core.source.hitomi

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 一页 nozomi 的结果。 */
internal data class HitomiIdPage(
    val ids: List<Long>,
    val hasMore: Boolean,
)

/** 简单令牌桶：容量 8，按 8 req/s 回填。 */
internal class HitomiThrottle(
    private val capacity: Int = 8,
    private val perSecond: Double = 8.0,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val mutex = Mutex()
    private var tokens = capacity.toDouble()
    private var lastAt = 0L

    suspend fun acquire() = mutex.withLock {
        if (lastAt == 0L) lastAt = clock()
        while (true) {
            val now = clock()
            tokens = (tokens + (now - lastAt) * perSecond / 1000.0).coerceAtMost(capacity.toDouble())
            lastAt = now
            if (tokens >= 1.0) {
                tokens -= 1.0
                return@withLock
            }
            delay(40)
        }
    }
}

/**
 * hitomi 的网络层：域名发现、请求重试、进程内缓存。
 *
 * 只依赖 core 的 [SourceHttp]，Android 用 OkHttp、iOS 用 Darwin 各自实现；
 * 失败在这里统一翻译成 [SourceException]，上层不用再管 IOException。
 */
internal class HitomiApi(
    private val http: SourceHttp,
    private val fallbackDomain: String? = null,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val domainCache = TtlCache<String, String>(4, DOMAIN_TTL_MS, clock)
    private val galleryCache = TtlCache<Long, HitomiGallery>(500, GALLERY_TTL_MS, clock)
    private val ggCache = TtlCache<String, HitomiGg>(4, GG_TTL_MS, clock)
    private val versionCache = TtlCache<String, String>(4, VERSION_TTL_MS, clock)
    private val nozomiCache = TtlCache<String, List<Long>>(16, NOZOMI_TTL_MS, clock)

    private val throttle = HitomiThrottle(clock = clock)

    // 首页/gg.js/版本号只允许一个协程去拉，其余等结果：
    // 列表一次并发水合 6 本，没有单飞的话会同时发 6 次同一个请求。
    private val domainLock = Mutex()
    private val ggLock = Mutex()
    private val versionLock = Mutex()

    /** 首页发现到的域名，6 小时有效；[force] 用于手工重试。 */
    suspend fun domain(force: Boolean = false): String {
        if (!force) domainCache.get(DOMAIN_KEY)?.let { return it }
        return domainLock.withLock {
            if (!force) domainCache.get(DOMAIN_KEY)?.let { return@withLock it }
            val configured = fallbackDomain?.trim()?.trim('/', '.')?.takeIf { it.isNotBlank() }
            val discovered = try {
                request(HitomiEndpoints.HOME, HitomiEndpoints.apiHeaders(), null).text()
                    .let(HitomiEndpoints::discoverDomain)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            val resolved = discovered ?: configured
                ?: throw SourceException.Network("hitomi 域名发现失败，检查网络或在设置里手填静态域名")
            domainCache.put(DOMAIN_KEY, resolved)
            resolved
        }
    }

    suspend fun gallery(id: Long, force: Boolean = false): HitomiGallery {
        if (!force) galleryCache.get(id)?.let { return it }
        val domain = domain()
        val response = request(HitomiEndpoints.gallery(domain, id), HitomiEndpoints.apiHeaders(), null)
        val gallery = HitomiJson.parseGallery(response.text())
        galleryCache.put(id, gallery)
        return gallery
    }

    suspend fun gg(force: Boolean = false): HitomiGg {
        val domain = domain()
        if (!force) ggCache.get(domain)?.let { return it }
        return ggLock.withLock {
            if (!force) ggCache.get(domain)?.let { return@withLock it }
            val response = request(HitomiEndpoints.ggJs(domain), HitomiEndpoints.apiHeaders(), null)
            val gg = HitomiImages.parseGg(response.text())
            ggCache.put(domain, gg)
            gg
        }
    }

    suspend fun version(force: Boolean = false): String {
        val domain = domain()
        if (!force) versionCache.get(domain)?.let { return it }
        return versionLock.withLock {
            if (!force) versionCache.get(domain)?.let { return@withLock it }
            val text = request(HitomiEndpoints.indexVersion(domain), HitomiEndpoints.apiHeaders(), null).text().trim()
            if (text.isEmpty() || text.any { !it.isDigit() }) {
                throw SourceException.Parse("hitomi 索引版本号异常：${text.take(60)}")
            }
            versionCache.put(domain, text)
            text
        }
    }

    /** 清掉 gg.js（图片 404 时刷新一次域名映射）。 */
    suspend fun invalidateImages() {
        ggCache.clear()
    }

    /** 读一页 nozomi：按 4 字节对齐的 Range，总量从 Content-Range 头拿。 */
    suspend fun nozomiPage(url: String, page: Int, pageSize: Int): HitomiIdPage {
        val start = page.toLong() * pageSize * ID_SIZE
        if (start < 0) return HitomiIdPage(emptyList(), hasMore = false)
        val end = start + pageSize.toLong() * ID_SIZE - 1
        val response = try {
            request(url, HitomiEndpoints.apiHeaders(), start..end)
        } catch (e: SourceException.Http) {
            // 翻过尾页时 nginx 会回 416，这不是错误，就是一页空结果
            if (e.status == 416) return HitomiIdPage(emptyList(), hasMore = false)
            throw e
        }
        val body = response.body
        val totalBytes = parseContentRangeTotal(response.header("content-range"))
            ?: body.size.toLong()
        val offset: Int
        val length: Int
        if (response.status == 206) {
            offset = 0
            length = minOf(body.size, (pageSize * ID_SIZE).toInt())
        } else {
            // 服务端忽略了 Range：整包回来了，自己切一段
            offset = minOf(start, body.size.toLong()).toInt()
            length = minOf(body.size - offset, pageSize * ID_SIZE).coerceAtLeast(0)
        }
        val ids = decodeIds(body, offset, length / ID_SIZE)
        val consumed = start + ids.size.toLong() * ID_SIZE
        return HitomiIdPage(ids = ids, hasMore = ids.isNotEmpty() && consumed < totalBytes)
    }

    /** 整个 nozomi 文件（语言过滤用）。大文件，所以有 10 分钟缓存。 */
    suspend fun nozomiAll(url: String): List<Long> {
        nozomiCache.get(url)?.let { return it }
        val body = request(url, HitomiEndpoints.apiHeaders(), null).body
        val ids = decodeIds(body, 0, body.size / ID_SIZE)
        nozomiCache.put(url, ids)
        return ids
    }

    /** 带重试的 GET：网络异常退避重试 2 次，429 按 Retry-After 等。 */
    suspend fun request(
        url: String,
        headers: Map<String, String>,
        range: LongRange? = null,
    ): com.ehviewer.core.source.SourceResponse {
        var lastError: Throwable? = null
        for (attempt in 0..RETRIES) {
            throttle.acquire()
            try {
                val response = http.get(url, headers, range)
                val status = response.status
                if (status in 200..299) return response
                if (status == 429) {
                    val retryAfter = response.header("retry-after")?.toLongOrNull()
                    if (attempt < RETRIES) {
                        sleep((retryAfter?.times(1000) ?: 3000L).coerceIn(200L, 15_000L))
                        continue
                    }
                    throw SourceException.RateLimited(retryAfter)
                }
                if (status == 404 || status == 410) throw SourceException.NotFound(url)
                throw SourceException.Http(status, url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SourceException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                if (attempt < RETRIES) sleep(if (attempt == 0) 500 else 1500)
            }
        }
        throw SourceException.Network(lastError?.message ?: "hitomi 网络错误", lastError)
    }

    companion object {
        private const val ID_SIZE = 4
        private const val RETRIES = 2
        private const val DOMAIN_KEY = "domain"

        private const val DOMAIN_TTL_MS = 6 * 60 * 60 * 1000L
        private const val GALLERY_TTL_MS = 24 * 60 * 60 * 1000L
        private const val GG_TTL_MS = 10 * 60 * 1000L
        private const val VERSION_TTL_MS = 60 * 60 * 1000L
        private const val NOZOMI_TTL_MS = 10 * 60 * 1000L

        /** `bytes 0-99/5013216` → 5013216。 */
        fun parseContentRangeTotal(value: String?): Long? {
            val total = value?.substringAfterLast('/', "")?.trim() ?: return null
            if (total.isEmpty() || total == "*") return null
            return total.toLongOrNull()
        }

        /** 大端 int32 → gallery id。id 都是正整数，负值/0 直接丢。 */
        fun decodeIds(bytes: ByteArray, offset: Int, count: Int): List<Long> {
            if (offset < 0 || count <= 0 || offset > bytes.size) return emptyList()
            val limit = minOf(count, (bytes.size - offset) / ID_SIZE)
            val ids = ArrayList<Long>(limit)
            for (i in 0 until limit) {
                val p = offset + i * ID_SIZE
                val value = ((bytes[p].toLong() and 0xFF) shl 24) or
                    ((bytes[p + 1].toLong() and 0xFF) shl 16) or
                    ((bytes[p + 2].toLong() and 0xFF) shl 8) or
                    (bytes[p + 3].toLong() and 0xFF)
                if (value > 0) ids.add(value)
            }
            return ids
        }
    }
}
