package com.hippo.ehviewer.ios.source

import com.hippo.ehviewer.ios.store.Prefs

/**
 * iOS 的阅读进度。
 *
 * Android 用 Room 的 `PROGRESS` 表（`(SITE, GID)` 主键，值 0-based），iOS 不碰 core 的数据层，
 * 统一存进 [Prefs]：**key = `progress.<SITE>.<galleryId>`，值是逻辑页号（0-based）**。
 *
 * 为什么是「逻辑页号」而不是「屏号」：双页一屏两页、纵向滚动一页一项，
 * 存屏号的话切换单/双页模式就全错位；存页号后由 `TwoPagePager.pageToScreen` 换算，
 * 和 Android 的口径一致（书虫那轮的教训：起始页非 0 时按屏算会移位）。
 *
 * 多话的源（禁漫、将来的 picacg）用 **章节 id** 当 galleryId，一话一条进度，
 * 这样第 1 话读到 8 页不会让第 2 话也从第 8 页开始。
 *
 * 已知限制：这是个预先分配 key 的字符串存法，没有「排除已读完」「按时间排序」这类能力。
 * 等做下载/跨设备进度时再考虑挪进 core 的数据层。
 */
object ReadProgress {

    /**
     * Prefs 的 key。阅读器和详情页必须走同一个函数，否则「續讀」和实际落点会不一致。
     *
     * [chapter] 只有多话本才传：同一本书的每一话各自一条进度，否则第 1 话读到第 3 页
     * 会让第 2 话也从第 3 页开始。单话本保持原来的 key（老进度不用迁移）。
     */
    fun keyOf(site: Site, galleryId: Long, chapter: Int? = null): String =
        if (chapter == null) "progress.${site.name}.$galleryId"
        else "progress.${site.name}.$galleryId.c$chapter"

    /** 原始值（0-based），没有就 null。不做越界修正。 */
    fun raw(site: Site, galleryId: Long, chapter: Int? = null): Int? =
        Prefs.getString(keyOf(site, galleryId, chapter))?.toIntOrNull()

    /**
     * 该从第几页接着读（0-based）；返回 null 表示「没有可用进度，从第 1 页开始」。
     *
     * 三种情况算没有进度：[Prefs] 里没有、记的是第 1 页（0）、页数已知而记的页号已经越界
     * （换了新版本页数变少）。越界的那种直接按最后一页算，不至于让阅读器闪一下再被夹回来。
     */
    fun resumePage(site: Site, galleryId: Long, pageCount: Int, chapter: Int? = null): Int? {
        val saved = raw(site, galleryId, chapter) ?: return null
        if (saved <= 0) return null
        if (pageCount > 0) {
            val last = pageCount - 1
            if (saved > last) return last
        }
        return saved
    }

    /** 详情页按钮上的「續讀 N」（1-based，给人看的）；没有进度时 null。 */
    fun resumeLabel(site: Site, galleryId: Long, pageCount: Int): String? {
        val page = resumePage(site, galleryId, pageCount) ?: return null
        return "續讀 ${page + 1}"
    }

    fun write(site: Site, galleryId: Long, page: Int, chapter: Int? = null) {
        if (page < 0) return
        Prefs.putString(keyOf(site, galleryId, chapter), page.toString())
    }

    fun clear(site: Site, galleryId: Long) {
        Prefs.remove(keyOf(site, galleryId))
    }
}
