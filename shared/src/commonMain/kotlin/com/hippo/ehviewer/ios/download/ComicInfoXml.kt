package com.hippo.ehviewer.ios.download

/**
 * 生成 `ComicInfo.xml`（ComicRack / Anansi 的 v2 schema 子集）。
 *
 * 字段对着 Android 的 `ComicInfo.kt` 取：仓库、作者、题材标签、站点链接、页数、语言。
 * iOS 这边没有 Android 的 `GalleryDetail` 全量元数据，能拿到的就填，拿不到的**不写标签**
 * （空标签比写空串干净，读的一方也更好判）。
 *
 * 注意：`pageCount` 必须是**实际打包的页数**（Android 的 `buildCbz` 也这么覆盖）。
 */
object ComicInfoXml {

    fun build(
        title: String,
        pageCount: Int,
        web: String? = null,
        artists: List<String> = emptyList(),
        tags: List<String> = emptyList(),
        language: String? = null,
    ): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<ComicInfo xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"")
        append(" xsi:noNamespaceSchemaLocation=\"https://raw.githubusercontent.com/anansi-project/")
        append("comicinfo/main/schema/v2.0/ComicInfo.xsd\">\n")
        element("Series", title)
        if (artists.isNotEmpty()) element("Penciller", artists.joinToString(","))
        if (tags.isNotEmpty()) element("Genre", tags.joinToString(","))
        if (language != null) element("LanguageISO", language)
        if (web != null) element("Web", web)
        element("PageCount", pageCount.toString())
        append("</ComicInfo>\n")
    }

    private fun StringBuilder.element(name: String, value: String) {
        if (value.isBlank()) return
        append("  <").append(name).append('>')
        append(escape(value))
        append("</").append(name).append(">\n")
    }

    private fun escape(text: String): String = buildString(text.length) {
        text.forEach { ch ->
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }
}
