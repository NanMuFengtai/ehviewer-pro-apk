package com.hippo.ehviewer.ios.source

import androidx.compose.ui.graphics.Color
import com.ehviewer.core.source.search.ResearchSource

/** 内容源。和 Android 侧的 Sites 一一对应。 */
enum class Site(val label: String, val short: String, val accent: Color, val hasToken: Boolean) {
    EHENTAI("E站", "E", Color(0xFFE39A3B), true),
    NHENTAI("N站", "N", Color(0xFFE0678A), false),
    HITOMI("H站", "H", Color(0xFF4C9FD0), false),
    /** 哔咔：唯一需要登录的 core 源，也是唯一「一本书多话」的源。 */
    PICACG("哔咔", "哔", Color(0xFFF06292), false),
    JMCOMIC("禁漫", "禁", Color(0xFF7D6BD6), false),
    HTMANGA("绅漫", "漫", Color(0xFF2FA4A0), false),
}

/**
 * 站点 → 换源重搜里的源。禁漫和哔咔不在这套映射里，
 * 返回 null 表示「这站不参与换源」，界面就不给入口。
 */
fun Site.toResearchSource(): ResearchSource? = when (this) {
    Site.EHENTAI -> ResearchSource.EH
    Site.NHENTAI -> ResearchSource.NHENTAI
    Site.HITOMI -> ResearchSource.HITOMI
    Site.HTMANGA -> ResearchSource.HTMANGA
    // 哔咔也进了换源表（渔夫 43506e5 加进 core 的 ResearchSource）；禁漫仍未接
    Site.PICACG -> ResearchSource.PICACG
    Site.JMCOMIC -> null
}

/** core 源里用字符串 id 的站（hitomi / 绅漫 / 哔咔）；E/N/禁 走各自的老实现。 */
val Site.coreSourceId: com.ehviewer.core.source.SourceId?
    get() = when (this) {
        Site.HITOMI -> com.ehviewer.core.source.SourceId.HITOMI
        Site.HTMANGA -> com.ehviewer.core.source.SourceId.HTMANGA
        Site.PICACG -> com.ehviewer.core.source.SourceId.PICACG
        Site.EHENTAI, Site.NHENTAI, Site.JMCOMIC -> null
    }

/** 列表里的一条，各站统一成同一个形状给 UI 用。 */
data class ListEntry(
    val id: Long,
    val token: String,
    val title: String,
    val thumb: String,
    val pages: Int,
    val meta: String,
    val category: Int = 0,
    val language: String? = null,
    /**
     * 拉封面必须带的头。hitomi 的缩略图不带 `Referer: https://hitomi.la/` 会 404，
     * 所以这张图不能只把 URL 交给 Coil，得连头一起传（见 [com.hippo.ehviewer.ios.ui.HeaderImage]）。
     * E/N/禁 三个站留空。
     */
    val thumbHeaders: Map<String, String> = emptyMap(),
)
