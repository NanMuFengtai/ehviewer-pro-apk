package com.hippo.ehviewer.download.source

import com.ehviewer.core.download.SourceDownloader
import com.ehviewer.core.model.SiteKey
import java.util.concurrent.ConcurrentHashMap

/**
 * 站点 → 取页器。
 *
 * 注册点放在 `EhApplication.onCreate`（各源自己的初始化里），因为实现要依赖各源的
 * Repository/Http；这里只存表，不做任何初始化，单测可以直接塞 fake。
 */
object SourceDownloaders {
    private val map = ConcurrentHashMap<String, SourceDownloader>()

    /** 站点自己算「整本应有多少页」；分话下载时 runner 的单次 total 只是那一话。 */
    private val pageTotals = ConcurrentHashMap<String, suspend (galleryId: String) -> Int>()

    fun register(site: String, downloader: SourceDownloader) {
        map[site] = downloader
    }

    fun unregister(site: String) {
        map.remove(site)
    }

    fun of(site: String): SourceDownloader? = map[site]

    /**
     * 这次下载该不该走新链路。
     *
     * E 站永远返回 null（走 SpiderQueen）；没注册的站点也返回 null（当作「暂不支持下载」）。
     */
    fun forSiteOrNull(site: String): SourceDownloader? = if (site == SiteKey.EH) null else map[site]

    /**
     * 注册「整本页数」的计算方式。
     *
     * 只有会「一次下一话」的源需要（picacg）：runner 结算时拿到的是本次任务的页数，
     * 直接写回卡片会显示成单话的页数。默认 0 表示「本次任务的 total 就是整本」。
     */
    fun registerPageTotal(site: String, compute: suspend (galleryId: String) -> Int) {
        pageTotals[site] = compute
    }

    /** 整本页数；没有注册或算不出来时返回 0。 */
    suspend fun pageTotalOf(site: String, galleryId: String): Int = pageTotals[site]?.invoke(galleryId) ?: 0

    /** 只有测试用：清空注册表。 */
    internal fun clearForTest() {
        map.clear()
        pageTotals.clear()
    }
}
