package com.hippo.ehviewer

import com.ehviewer.core.model.SiteKey

/**
 * 内容源常量。
 *
 * [Settings.contentSource] 里存的就是这里的值，决定抽屉里的导航项和页面走哪套实现。
 * E 站内部还有 E / EX 之分，那个仍然由 [Settings.gallerySite] 管，不要和本值混淆。
 */
object Sites {
    const val EH = 0
    const val NHENTAI = 1
    const val JM = 2
    const val HITOMI = 3
    const val HTMANGA = 4

    /** 哔咔（picacg）：没有账号时列表页只会显示「去登录」。 */
    const val PICACG = 5

    val all = intArrayOf(EH, NHENTAI, JM, HITOMI, HTMANGA, PICACG)

    fun isNhentai(value: Int) = value == NHENTAI

    fun isJm(value: Int) = value == JM

    fun isHitomi(value: Int) = value == HITOMI

    fun isHtmanga(value: Int) = value == HTMANGA

    fun isPicacg(value: Int) = value == PICACG

    /**
     * 内容源 Int → 数据库里的站点标识（[com.ehviewer.core.model.SiteKey]）。
     *
     * 所有「按 gid 查库」的调用点都要经过它拿 site，不要手写字符串常量。
     */
    fun keyOf(value: Int) = when (value) {
        NHENTAI -> SiteKey.NHENTAI
        JM -> SiteKey.JM
        HITOMI -> SiteKey.HITOMI
        HTMANGA -> SiteKey.HTMANGA
        PICACG -> SiteKey.PICACG
        else -> SiteKey.EH
    }

    /**
     * [keyOf] 的反向：站点标识 → 内容源 Int。合并页的条目靠它回原源。
     *
     * 不认识的值按 E 站算——和 [keyOf] 的 `else` 一致，两边别各写一套。
     */
    fun indexOf(key: String) = when (key) {
        SiteKey.NHENTAI -> NHENTAI
        SiteKey.JM -> JM
        SiteKey.HITOMI -> HITOMI
        SiteKey.HTMANGA -> HTMANGA
        SiteKey.PICACG -> PICACG
        else -> EH
    }
}
