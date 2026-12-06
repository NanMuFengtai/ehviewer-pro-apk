package com.hippo.ehviewer.ios.download

import com.hippo.ehviewer.ios.source.Site

/**
 * 下载根目录（各平台给绝对路径）。
 *
 * iOS 必须是 **Application Support**，不能用 Caches：Caches 会在磁盘吃紧时被系统清掉，
 * 用户明确要保留的内容不能放那儿。封面缓存（[com.hippo.ehviewer.ios.source.CoverCache]）继续放 Caches。
 */
expect object DownloadDirs {
    /** 例：`<Application Support>/downloads`。 */
    fun root(): String
}

/**
 * 下载目录的命名规则。
 *
 * **和 Android 对齐**：目录名 `sanitize("$gid-$title")`、文件名 `%08d.<ext>`（0-based 入参，
 * 落盘是 `00000001.webp`）。这两个规则决定了 `pages.json` 里的页顺序能不能和磁盘上的文件对上，
 * 改动前先看一眼 `docs/MULTI-SOURCE-DOWNLOAD.md` §4。
 */
object DownloadLayout {

    /** 一次下载的目录（相对 root）：`<site>/<gid-title>`。 */
    fun dirName(site: Site, galleryId: String, title: String): String =
        "${site.name.lowercase()}/${sanitize("$galleryId-$title")}"

    /** 页文件名：`00000001.webp`。和 Android 的 `perFilename(index)` 完全一致。 */
    fun pageName(index: Int, ext: String): String =
        (index + 1).toString().padStart(8, '0') + "." + ext

    /**
     * 文件名清洗：去掉尾部空格和点（Windows 不允许），非法字符换成 `_`，长度封顶 180。
     * Android 的 `FileUtils.sanitizeFilename` 用的是同一套思路（字符白名单），
     * 这里为了不把路径搞得难认，只换真正的危险字符。
     */
    fun sanitize(name: String): String {
        val trimmed = name.trimEnd(' ', '.').ifEmpty { "untitled" }
        val sb = StringBuilder(trimmed.length)
        for (ch in trimmed) {
            val bad = ch == '/' || ch == '\\' || ch == ':' || ch == '*' || ch == '?' ||
                ch == '"' || ch == '<' || ch == '>' || ch == '|' || ch.code < 0x20
            sb.append(if (bad) '_' else ch)
        }
        val result = sb.toString().trimEnd(' ', '.')
        return if (result.length <= 180) result else result.substring(0, 180).trimEnd(' ', '.')
    }

    /** 从 URL 推扩展名（htmanga 同一本里 webp/jpg 混排，按页推）。 */
    fun extensionOf(url: String, mimeType: String? = null): String {
        mimeType?.substringAfter("image/", "")?.substringBefore(';')?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { mime ->
                return when (mime) {
                    "jpeg" -> "jpg"
                    "webp", "jpg", "png", "gif", "avif" -> mime
                    else -> "jpg"
                }
            }
        val tail = url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "")
        return tail.lowercase().takeIf { it in setOf("webp", "jpg", "jpeg", "png", "gif", "avif") }
            ?.let { if (it == "jpeg") "jpg" else it }
            ?: "jpg"
    }
}
