package com.ehviewer.core.sync

/**
 * WebDAV 的 URL 处理：拼接、百分号编码、重定向解析。
 *
 * 全是纯函数、不碰网络。真实服务端（Nextcloud、群晖、坚果云）在这三件事上各有一套脾气，
 * 把它们独立出来才测得动：编码写错就是 404，重定向没跟就是 302 当成失败。
 *
 * 不引 `java.net.URI`：commonMain 里没有，iOS 也没有——手写这几条规则比引入 Ktor 的 URL 类型更可控。
 */
object DavUrl {
    /** 重定向到这几次就放弃，防循环。 */
    const val MAX_REDIRECTS: Int = 3

    /** RFC 3986 的 unreserved 之外一律编码；`/` 是路径分隔符，单独保留。 */
    private fun isUnreserved(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '.' || c == '_' || c == '~'

    private const val HEX = "0123456789ABCDEF"

    fun isAbsolute(url: String): Boolean {
        val t = url.trim()
        return t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true)
    }

    /**
     * 路径逐段编码：保留 `/`，其余非 unreserved 字符按 UTF-8 字节编成 `%XX`（大写）。
     *
     * `#` 必须编码——不编的话浏览器/HTTP 层会把它当成 fragment，请求路径被截断，
     * 服务端看到的是一个不存在的目录（这类 bug 在设备上表现为「目录突然 404」）。
     * `%` 也要编：否则已经出现过的 `%` 会被服务端二次解码。
     *
     * 注意：传进来的应当是**未编码**的路径。已经编码过的（`a%20b`）会被当成字面量编成 `a%2520b`。
     */
    fun encodePath(path: String): String = buildString {
        // 按 UTF-8 字节走，不按 Char：emoji 在 Kotlin 里是代理对，逐 Char 处理会把它拆坏
        path.encodeToByteArray().forEach { b ->
            val v = b.toInt() and 0xFF
            val c = v.toChar()
            when {
                c == '/' -> append('/')
                isUnreserved(c) -> append(c)
                else -> append('%').append(HEX[v shr 4]).append(HEX[v and 0x0F])
            }
        }
    }

    /** `https://host:8443`——重定向解析相对路径时需要它。 */
    fun originOf(url: String): String {
        val t = url.trim()
        val schemeEnd = t.indexOf("://")
        if (schemeEnd < 0) return ""
        val afterScheme = schemeEnd + 3
        val pathStart = t.indexOf('/', afterScheme)
        return if (pathStart < 0) t else t.substring(0, pathStart)
    }

    /**
     * 把 `Location` 解析成绝对 URL。
     *
     * 四种形态都要认（Nextcloud 三种都用过）：
     * - 绝对：`https://host/a/b`
     * - 协议相对：`//host/a/b`
     * - 根相对：`/a/b`
     * - 路径相对：`b`（相对当前路径所在目录）
     */
    fun resolve(base: String, location: String): String {
        val loc = location.trim()
        if (loc.isEmpty()) return base
        if (isAbsolute(loc)) return normalize(loc)
        if (loc.startsWith("//")) {
            val scheme = base.trim().substringBefore("://", "")
            return if (scheme.isEmpty()) loc else normalize("$scheme:$loc")
        }
        val origin = originOf(base)
        if (loc.startsWith("/")) return normalize(origin + loc)
        // 相对当前目录：去掉 base 最后一个 / 之后的部分（base 是文件就退到它所在目录）
        val dirEnd = base.lastIndexOf('/')
        val dir = if (dirEnd <= origin.length) "$origin/" else base.substring(0, dirEnd + 1)
        return normalize(dir + loc)
    }

    /**
     * 规范化路径里的 `.` 和 `..`。
     *
     * Nextcloud 的补斜杠重定向会给出 `../` 形式的 Location，不做这一步，请求会带着字面量
     * `..` 发给服务端——有的服务端当字面目录（404），有的直接拒绝。
     */
    fun normalize(url: String): String {
        val origin = originOf(url)
        if (origin.isEmpty()) return url
        val rest = url.substring(origin.length)
        val queryAt = rest.indexOf('?')
        val pathPart = if (queryAt < 0) rest else rest.substring(0, queryAt)
        val query = if (queryAt < 0) "" else rest.substring(queryAt)
        val stack = ArrayList<String>()
        pathPart.split('/').forEach { seg ->
            when (seg) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                else -> stack.add(seg)
            }
        }
        val trailingSlash = pathPart.endsWith("/") && stack.isNotEmpty()
        return origin + "/" + stack.joinToString("/") + (if (trailingSlash) "/" else "") + query
    }
}
