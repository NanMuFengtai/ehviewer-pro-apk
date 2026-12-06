package com.hippo.ehviewer.ios.source

import androidx.compose.ui.graphics.Color

/** 内容源。和 Android 侧的 Sites 一一对应。 */
enum class Site(val label: String, val short: String, val accent: Color, val hasToken: Boolean) {
    EHENTAI("E站", "E", Color(0xFFE39A3B), true),
    NHENTAI("N站", "N", Color(0xFFE0678A), false),
    HITOMI("H站", "H", Color(0xFF4C9FD0), false),
    JMCOMIC("禁漫", "禁", Color(0xFF7D6BD6), false),
    HTMANGA("绅漫", "漫", Color(0xFF2FA4A0), false),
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
