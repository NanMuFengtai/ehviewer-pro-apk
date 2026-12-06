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

    /** 只有测试用：清空注册表。 */
    internal fun clearForTest() = map.clear()
}
