package com.hippo.ehviewer.picacg

import java.util.concurrent.ConcurrentHashMap

/**
 * 「这一次只下某一话」的**一次性请求**。
 *
 * 为什么需要它：跑任务的是 `SourceDownloadRunner`，它只认 `(SITE, GID)` 这一条下载记录，
 * 调取页器时固定传 `chapter = null`（它不知道详情页刚才点了哪一话）；
 * 而 `DOWNLOADS` 表里也没有「章节」这一列，加列是数据层的事，不该为了这个功能动 schema。
 *
 * 所以选择放在进程内的一个小表里，取页器在 `plan()` 里消费。同一进程内有效：
 * `DownloadService` 没有独立 process，服务里的取页和这里读的是同一个对象。
 *
 * 两个约定：
 * 1. **整本下载必须先 [clear]**，否则会接着上一次的单话选择；
 * 2. 一个任务跑完不自动清：runner 失败后会重新 `plan()` 一次（PLAN_REFRESH），
 *    清早了那次刷新就变回整本。用户下次点整本/别的单话时会覆盖。
 */
object PicacgChapterRequest {

    private val requests = ConcurrentHashMap<String, String>()

    /** 指定下一次下载只做这一话。 */
    fun set(galleryId: String, chapter: String) {
        requests[galleryId.trim().lowercase()] = chapter
    }

    /** 下一次下载整本（把之前的单话选择撤掉）。 */
    fun clear(galleryId: String) {
        requests.remove(galleryId.trim().lowercase())
    }

    /** 取当前选择；没有返回 null。 */
    fun get(galleryId: String): String? = requests[galleryId.trim().lowercase()]
}
