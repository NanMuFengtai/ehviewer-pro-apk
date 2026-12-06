package com.hippo.ehviewer.download.source

/** 推不出扩展名时的兜底。 */
const val DEFAULT_DOWNLOAD_EXT: String = "jpg"

/** 扩展名合法长度上限，和 CBZ 校验（`\w{3,4}`）保持一致。 */
private const val MAX_EXT_LENGTH = 4

/**
 * 下载时的一页。
 *
 * 只描述「这一页怎么拿」，不关心站点：直链源（hitomi、绅士漫画）每页就是一个 URL
 * 加一组请求头；需要登录的源把鉴权头一起放进来即可。
 */
data class DownloadPage(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** 不带点；为空时按 URL 后缀推，再推不出来用 [DEFAULT_DOWNLOAD_EXT]。 */
    val ext: String? = null,
)

/** 从 URL 或 mime 后缀里抠扩展名；抠不出来返回 null。 */
fun normalizeExtension(raw: String?): String? {
    val text = raw?.trim()?.lowercase() ?: return null
    if (text.isEmpty()) return null
    // 允许传 "image/webp"、"webp"、".webp" 三种写法
    val candidate = text.substringAfterLast('/').removePrefix(".")
    if (candidate.length !in 2..MAX_EXT_LENGTH) return null
    if (!candidate.all { it.isLetterOrDigit() }) return null
    // jpeg 统一成 jpg：文件名短一点，阅读器与 CBZ 校验都只认字母数字
    return if (candidate == "jpeg") "jpg" else candidate
}

/** URL 路径里的后缀（忽略 query）。 */
fun extensionFromUrl(url: String): String? {
    val path = url.substringBefore('?').substringBefore('#')
    val name = path.substringAfterLast('/')
    if (!name.contains('.')) return null
    return normalizeExtension(name.substringAfterLast('.'))
}

/** 这一页落盘该用的扩展名。 */
fun DownloadPage.extension(): String = normalizeExtension(ext) ?: extensionFromUrl(url) ?: DEFAULT_DOWNLOAD_EXT

/**
 * 断点计划：总页数 [total]，已经落盘的页号是 [existing]，返回还要下的页号（升序）。
 *
 * 越界的页号直接忽略（页数变少时老文件会留在目录里，不能因为多出来的文件就不下）。
 */
fun pendingPages(total: Int, existing: Set<Int>): List<Int> {
    if (total <= 0) return emptyList()
    return (0 until total).filter { it !in existing }
}

/**
 * 从目录里的文件名还原「第几页已有」。
 *
 * 只认 `%08d.<字母数字>`（[com.hippo.ehviewer.spider.perFilename] 的形状），
 * `.tmp` 分片、`ComicInfo.xml`、`.cbz` 全部忽略。
 * 返回页号 → 字节数，字节数用于续传时先把已下的量算进进度。
 */
fun existingPages(names: List<String>, sizes: Map<String, Long> = emptyMap(), total: Int): Map<Int, Long> {
    if (total <= 0) return emptyMap()
    val result = LinkedHashMap<Int, Long>()
    names.forEach { name ->
        val dot = name.indexOf('.')
        if (dot != 8) return@forEach
        // 文件名是 %08d（[perFilename] = 页号 + 1），这里换回 0 基页号
        val index = (name.substring(0, dot).toIntOrNull() ?: return@forEach) - 1
        if (index !in 0 until total) return@forEach
        val ext = name.substring(dot + 1)
        if (ext.length !in 2..MAX_EXT_LENGTH || !ext.all { it.isLetterOrDigit() }) return@forEach
        // 下载中的分片（%08d.tmp）不算已下好
        if (ext == "tmp") return@forEach
        result[index] = sizes[name] ?: 0L
    }
    return result
}
