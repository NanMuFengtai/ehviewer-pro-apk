package com.hippo.ehviewer.download.source

import com.ehviewer.core.model.SiteKey
import java.util.concurrent.ConcurrentHashMap

/**
 * 非 E 站的下载取页器。
 *
 * 只回答一个问题：这本的第 1..N 页分别是什么 URL、带什么请求头、存成什么扩展名。
 * 落盘、断点、进度、CBZ、通知全在 [SourceDownloadRunner] 和现有的 DownloadManager 里，
 * 每个源要写的代码就是「调自己 Repository 拿页表，转成 [DownloadPage]」。
 *
 * E 站不实现这个接口：它的分页要靠 H@H 节点、ptoken、原图兜底与 racing，
 * 走原来的 SpiderQueen，两边互不影响。
 */
interface SourceDownloader {
    /**
     * 这本要下的章节与页表；失败直接抛，由 runner 转成任务失败。
     *
     * 单话源返回一个 `id = null` 的 chapter；多话源（picacg）按阅读顺序返回多话，
     * 每话可以用 [ChapterPlan.dirName] 指定自己的子目录名。
     *
     * id 用 String：picacg 的 comic id 是 24 位十六进制，装不进 Long。
     * 需要数字的源自己 `toLongOrNull()`，拿不到就抛（由 runner 转成任务失败）。
     *
     * @param chapter 多话本的一话（picacg）；单话本传 null。
     */
    suspend fun plan(galleryId: String, chapter: String? = null): DownloadPlan
}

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
