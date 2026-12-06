package com.ehviewer.core.source.htmanga

/**
 * 极简 HTML 解析器（commonMain，Android/iOS 共用）。
 *
 * 只做 wnacg 页面需要的事：切标签、收属性、按顺序拼文本、按 tag/class 找节点。
 * 不做完整 HTML5 树构建（浏览器级自动闭合与纠错）：站点是 jQuery 时代的手写 HTML，
 * 结构比解析后的 DOM 简单得多；遇到坏标记宁可少解析一点，也不抛异常。
 *
 * 选择这个方案（而不是引 KMP 版 jsoup / 只在 Android 用 jsoup）见 docs/HTMANGA-PARSER.md。
 */
class HtmlNode(
    val tag: String,
    val attributes: Map<String, String>,
) {
    var parent: HtmlNode? = null
        private set

    // 文本和子节点按文档顺序存放，text() 才能拼出正确顺序
    private val content = ArrayList<Any>()

    val children: List<HtmlNode>
        get() = content.filterIsInstance<HtmlNode>()

    fun attr(name: String): String? = attributes[name.lowercase()]

    fun hasClass(name: String): Boolean = attributes["class"]
        ?.split(' ', '\t', '\n', '\r')
        ?.any { it.equals(name, ignoreCase = true) } == true

    /** 自身 + 全部后代文本，按文档顺序。 */
    fun text(): String = buildString { appendTextTo(this) }

    /** 只要自身的直接文本（不递归子节点）。 */
    fun ownText(): String = buildString {
        for (item in content) if (item is String) append(item)
    }

    fun descendants(): Sequence<HtmlNode> = sequence {
        for (item in content) {
            if (item is HtmlNode) {
                yield(item)
                yieldAll(item.descendants())
            }
        }
    }

    fun descendants(tag: String): List<HtmlNode> = descendants().filter { it.tag == tag.lowercase() }.toList()

    fun descendantsByClass(className: String): List<HtmlNode> = descendants().filter { it.hasClass(className) }.toList()

    fun firstDescendant(tag: String): HtmlNode? = descendants().firstOrNull { it.tag == tag.lowercase() }

    fun firstDescendantByClass(className: String): HtmlNode? = descendants().firstOrNull { it.hasClass(className) }

    /** 最近一个带该 class 的祖先，找不到返回 null。 */
    fun closestByClass(className: String): HtmlNode? {
        var node = parent
        while (node != null) {
            if (node.hasClass(className)) return node
            node = node.parent
        }
        return null
    }

    internal fun add(node: HtmlNode) {
        node.parent = this
        content.add(node)
    }

    internal fun addText(text: String) {
        if (text.isNotEmpty()) content.add(text)
    }

    private fun appendTextTo(builder: StringBuilder) {
        for (item in content) {
            when (item) {
                is String -> builder.append(item)
                is HtmlNode -> item.appendTextTo(builder)
            }
        }
    }

    override fun toString(): String = "<$tag class=${attributes["class"]}>"

    companion object {
        /** 解析一整页 HTML，返回虚拟根节点（#root）。 */
        fun parse(html: String): HtmlNode = HtmlParser.parse(html)
    }
}

internal object HtmlParser {
    private val voidTags = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input",
        "link", "meta", "param", "source", "track", "wbr",
    )

    // 这些标签里的内容按原始文本处理：里面出现的 '<' 不是标签
    private val rawTextTags = setOf("script", "style", "textarea", "title")

    private val tagNameStop = setOf(' ', '\t', '\n', '\r', '>', '/')

    fun parse(html: String): HtmlNode {
        val root = HtmlNode("#root", emptyMap())
        val stack = ArrayList<HtmlNode>()
        stack.add(root)
        val length = html.length
        var i = 0

        fun current() = stack[stack.size - 1]

        while (i < length) {
            val lt = html.indexOf('<', i)
            if (lt < 0) {
                current().addText(decodeEntities(html.substring(i)))
                break
            }
            if (lt > i) current().addText(decodeEntities(html.substring(i, lt)))

            when {
                html.startsWith("<!--", lt) -> {
                    val end = html.indexOf("-->", lt + 4)
                    i = if (end < 0) length else end + 3
                }
                html.startsWith("<!", lt) || html.startsWith("<?", lt) -> {
                    val end = html.indexOf('>', lt)
                    i = if (end < 0) length else end + 1
                }
                html.startsWith("</", lt) -> {
                    val end = html.indexOf('>', lt)
                    if (end < 0) {
                        i = length
                    } else {
                        val name = html.substring(lt + 2, end).trim().substringBefore(' ')
                            .trim().trimEnd('/').lowercase()
                        // 容错：栈里找不到同名节点就忽略这个结束标签，不破坏已建好的树
                        val index = stack.indexOfLast { it.tag.equals(name, ignoreCase = true) }
                        if (index > 0) {
                            while (stack.size > index) stack.removeAt(stack.size - 1)
                        }
                        i = end + 1
                    }
                }
                else -> {
                    var j = lt + 1
                    val nameStart = j
                    while (j < length && html[j] !in tagNameStop) j++
                    val rawName = html.substring(nameStart, j).lowercase()
                    if (rawName.isEmpty() || !rawName[0].isLetter()) {
                        // 不是标签（例如文本里的 "<3"），当作普通字符
                        current().addText("<")
                        i = lt + 1
                        continue
                    }
                    val attributes = HashMap<String, String>()
                    var selfClosing = false
                    while (j < length) {
                        val c = html[j]
                        if (c == '>') {
                            j++
                            break
                        }
                        if (c == '/') {
                            if (j + 1 < length && html[j + 1] == '>') {
                                selfClosing = true
                                j += 2
                                break
                            }
                            j++
                            continue
                        }
                        if (c.isWhitespace()) {
                            j++
                            continue
                        }
                        val attrNameStart = j
                        while (j < length && !html[j].isWhitespace() && html[j] != '=' &&
                            html[j] != '>' && html[j] != '/'
                        ) {
                            j++
                        }
                        val attrName = html.substring(attrNameStart, j).lowercase()
                        while (j < length && html[j].isWhitespace()) j++
                        var value = ""
                        if (j < length && html[j] == '=') {
                            j++
                            while (j < length && html[j].isWhitespace()) j++
                            if (j < length && (html[j] == '"' || html[j] == '\'')) {
                                val quote = html[j]
                                j++
                                val valueStart = j
                                while (j < length && html[j] != quote) j++
                                value = html.substring(valueStart, j)
                                if (j < length) j++
                            } else {
                                val valueStart = j
                                while (j < length && !html[j].isWhitespace() && html[j] != '>') j++
                                value = html.substring(valueStart, j)
                            }
                        }
                        if (attrName.isNotEmpty()) attributes[attrName] = decodeEntities(value)
                    }
                    i = j
                    val node = HtmlNode(rawName, attributes)
                    current().add(node)
                    if (selfClosing || rawName in voidTags) continue
                    if (rawName in rawTextTags) {
                        val close = Regex("</\\s*$rawName\\s*>", RegexOption.IGNORE_CASE).find(html, i)
                        val end = close?.range?.first ?: length
                        node.addText(html.substring(i, end))
                        i = if (close != null) close.range.last + 1 else length
                    } else {
                        stack.add(node)
                    }
                }
            }
        }
        return root
    }
}

private val namedEntities = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00A0",
    "hellip" to "…", "mdash" to "—", "ndash" to "–", "middot" to "·", "bull" to "•",
    "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”",
    "laquo" to "«", "raquo" to "»", "times" to "×", "divide" to "÷",
    "copy" to "©", "reg" to "®", "trade" to "™", "deg" to "°", "plusmn" to "±",
    "sect" to "§", "para" to "¶", "yen" to "¥", "euro" to "€", "pound" to "£",
    "frac12" to "½", "larr" to "←", "rarr" to "→", "uarr" to "↑", "darr" to "↓",
)

internal fun decodeEntities(raw: String): String {
    if ('&' !in raw) return raw
    val builder = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
        val c = raw[i]
        if (c == '&') {
            val semi = raw.indexOf(';', i + 1)
            if (semi in (i + 2)..(i + 12)) {
                val decoded = decodeEntity(raw.substring(i + 1, semi))
                if (decoded != null) {
                    builder.append(decoded)
                    i = semi + 1
                    continue
                }
            }
        }
        builder.append(c)
        i++
    }
    return builder.toString()
}

private fun decodeEntity(entity: String): String? {
    val lower = entity.lowercase()
    namedEntities[lower]?.let { return it }
    if (lower.startsWith("#")) {
        val code = if (lower.startsWith("#x")) {
            lower.drop(2).toIntOrNull(16)
        } else {
            lower.drop(1).toIntOrNull()
        }
        if (code != null && code in 1..0x10FFFF) return codePointToString(code)
    }
    return null
}

private fun codePointToString(code: Int): String = if (code <= 0xFFFF) {
    Char(code).toString()
} else {
    val offset = code - 0x10000
    Char(0xD800 + (offset shr 10)).toString() + Char(0xDC00 + (offset and 0x3FF)).toString()
}
