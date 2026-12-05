package com.ehviewer.core.sync

import nl.adaptivity.xmlutil.EventType
import nl.adaptivity.xmlutil.xmlStreaming

/** PROPFIND 回来的一个资源。 */
data class DavResource(
    /** 已解码的路径，以 `/` 开头；不含 scheme 与 host */
    val path: String,
    val isCollection: Boolean,
    val contentLength: Long?,
    val lastModified: String?,
    /** 去掉引号的 ETag */
    val etag: String?,
) {
    val name: String get() = path.substringAfterLast('/')
}

/**
 * WebDAV 的 `207 Multi-Status` 解析。
 *
 * 不用正则：各服务端的前缀（`d:` / `D:` / `lp1:` / 无前缀）和元素顺序都不一样，
 * 而且 Nextcloud 会同时回「200 的 propstat」和「404 的 propstat」，正则很容易把两者混起来。
 * 这里用 xmlutil 的流式 reader 按本地名匹配，前缀随便换。
 */
object DavXml {
    fun parseMultistatus(xml: String): List<DavResource> {
        if (xml.isBlank()) return emptyList()
        val resources = ArrayList<DavResource>()
        val reader = xmlStreaming.newReader(xml)
        try {
            var current: Builder? = null
            var capture: String? = null
            val text = StringBuilder()
            while (reader.hasNext()) {
                val event = reader.next()
                when (event) {
                    EventType.START_ELEMENT -> when (reader.localName) {
                        "response" -> current = Builder()
                        "collection" -> current?.isCollection = true
                        "href", "getcontentlength", "getlastmodified", "getetag" -> {
                            capture = reader.localName
                            text.clear()
                        }
                        else -> Unit
                    }
                    EventType.TEXT, EventType.CDSECT -> if (capture != null) text.append(reader.text)
                    EventType.END_ELEMENT -> {
                        val element = reader.localName
                        val builder = current
                        if (builder != null && capture == element) {
                            when (element) {
                                "href" -> builder.href = text.toString().trim()
                                "getcontentlength" -> builder.contentLength = text.toString().trim().toLongOrNull()
                                "getlastmodified" -> builder.lastModified = text.toString().trim()
                                "getetag" -> builder.etag = text.toString().trim().removeSurrounding("\"")
                            }
                        }
                        if (capture == element) capture = null
                        if (element == "response") builder?.let { resources += it.build() }
                        if (element == "response") current = null
                    }
                    else -> Unit
                }
            }
        } finally {
            runCatching { reader.close() }
        }
        return resources
    }

    private class Builder {
        var href: String = ""
        var isCollection: Boolean = false
        var contentLength: Long? = null
        var lastModified: String? = null
        var etag: String? = null

        fun build() = DavResource(
            path = normalizeDavPath(href),
            isCollection = isCollection,
            contentLength = contentLength,
            lastModified = lastModified,
            etag = etag,
        )
    }
}

/**
 * 把服务端给的 href 归一成「以 `/` 开头的已解码路径」。
 *
 * Nextcloud 回相对路径、群晖回绝对路径、有些回完整 URL，还有带 `..` 和中文百分号编码的。
 */
fun normalizeDavPath(href: String): String {
    var value = href.trim()
    if (value.isEmpty()) return "/"
    val schemeIndex = value.indexOf("://")
    if (schemeIndex > 0) {
        val pathStart = value.indexOf('/', schemeIndex + 3)
        value = if (pathStart >= 0) value.substring(pathStart) else "/"
    }
    value = value.substringBefore('?').substringBefore('#')
    value = percentDecode(value)
    if (!value.startsWith('/')) value = "/$value"
    while (value.length > 1 && value.endsWith('/')) value = value.dropLast(1)
    return value
}

/** 百分号解码（UTF-8）。KMP 里没有现成的 java.net.URLDecoder。 */
fun percentDecode(value: String): String {
    if ('%' !in value) return value
    val bytes = ArrayList<Byte>(value.length)
    var i = 0
    while (i < value.length) {
        val ch = value[i]
        if (ch == '%' && i + 2 < value.length) {
            val hex = value.substring(i + 1, i + 3).toIntOrNull(16)
            if (hex != null) {
                bytes += hex.toByte()
                i += 3
                continue
            }
        }
        // 非转义字符按 UTF-8 原样展开
        val chunk = value[i].toString().encodeToByteArray()
        chunk.forEach { bytes += it }
        i++
    }
    return bytes.toByteArray().decodeToString()
}
