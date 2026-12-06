package com.hippo.ehviewer.ui.screen.research

import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.search.SearchTermParser
import com.ehviewer.core.source.search.SearchTerms

/** 换源重搜支持的三个源，顺序就是 chip 的顺序。 */
enum class ResearchSource(
    /** 与 [SiteKey] 一致，卡片 key 用 `"$siteKey:$id"` 防两站同 id 串味。 */
    val siteKey: String,
    /** chip 上的单字标签。 */
    val label: String,
    /** 文案里用的名字。 */
    val displayName: String,
) {
    EH(SiteKey.EH, "E", "E-Hentai"),
    NHENTAI(SiteKey.NHENTAI, "N", "nhentai"),
    HITOMI(SiteKey.HITOMI, "H", "hitomi"),

    /** 绅士漫画（wnacg）：HTML 源，只有关键词搜索，没有命名空间语法。 */
    HTMANGA(SiteKey.HTMANGA, "漫", "绅士漫画"),
    ;

    companion object {
        fun ofSiteKey(site: String): ResearchSource = entries.firstOrNull { it.siteKey == site } ?: EH
    }
}

/** 映射不了的原因。UI 按这个给文案，不靠字符串匹配。 */
enum class UnsupportedCode {
    /** 目标源没有语言过滤（nhentai）。 */
    LANGUAGE_FILTER,

    /** 目标源不支持 `-排除`。 */
    NEGATIVE_TERM,

    /** 纯数字编号只在它所属的源有效。 */
    GALLERY_ID,

    /** 映射之后什么都不剩。 */
    EMPTY_QUERY,
}

data class UnsupportedQuery(
    val code: UnsupportedCode,
    /** 原始查询或出问题的片段，直接在文案里引用。 */
    val detail: String,
    /** 给人看的解释。 */
    val message: String,
)

/**
 * 一个源这次的搜索怎么发。
 *
 * [text] 是真正送给该源搜索框/接口的字符串；[notices] 是「能搜但被降级了」的提示，
 * 和 [unsupported] 是两回事：不支持时**不要**返回空列表假装没结果。
 */
data class MappedQuery(
    val source: ResearchSource,
    val text: String = "",
    val galleryId: Long? = null,
    val notices: List<String> = emptyList(),
    val unsupported: UnsupportedQuery? = null,
) {
    val canSearch: Boolean get() = unsupported == null
}

/**
 * 换源重搜的查询映射（纯函数）。
 *
 * 三个源的语法能力差别很大：
 * - E/H 原生吃 `female:` / `artist:` / `language:` 和 `-排除`，原文直传；
 * - nhentai 只有关键词，`ns:value` 降级成 `value` 并明示，`language:` 与 `-排除` 直接判不支持；
 * - 纯数字编号（5～10 位）只在它所属的源有效，换源时提示而不是拿别的站的 id 去搜。
 *
 * 不支持的判断先于任何网络请求，所以「不支持」永远不会表现成「没找到」。
 */
object QueryMapping {

    fun map(raw: String, target: ResearchSource, origin: ResearchSource): MappedQuery {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return MappedQuery(
                source = target,
                unsupported = UnsupportedQuery(UnsupportedCode.EMPTY_QUERY, trimmed, "搜索词是空的"),
            )
        }

        SearchTermParser.looksLikeGalleryId(trimmed)?.let { id ->
            if (target == origin) {
                // 回到本源的编号：还是按 id 直达详情，交回原来的入口处理
                return MappedQuery(source = target, text = trimmed, galleryId = id, notices = emptyList())
            }
            return MappedQuery(
                source = target,
                unsupported = UnsupportedQuery(
                    UnsupportedCode.GALLERY_ID,
                    trimmed,
                    "编号 $id 只在${origin.displayName}有效，换源不能拿它当搜索词",
                ),
            )
        }

        val terms = SearchTermParser.parse(trimmed)
        return when (target) {
            ResearchSource.EH -> mapToEh(terms)
            ResearchSource.HITOMI -> MappedQuery(source = target, text = trimmed)
            ResearchSource.NHENTAI -> mapToNhentai(terms, trimmed)
            ResearchSource.HTMANGA -> mapToHtmanga(terms, trimmed)
        }
    }

    /**
     * E 站的搜索语法宽松但不接受「命名空间 + 多词值」不引号：
     * `female:sole female` 会被判成「female 只能按标题搜」，必须写成 `female:"sole female"`。
     * 其余照原文给，E 自己吃负词和 language:。
     */
    private fun mapToEh(terms: SearchTerms): MappedQuery {
        val parts = mutableListOf<String>()
        terms.positive.forEach { parts += ehTerm(it) }
        terms.negative.forEach { parts += "-" + ehTerm(it) }
        terms.language?.let { parts += "language:$it" }
        return MappedQuery(source = ResearchSource.EH, text = parts.joinToString(" "))
    }

    private fun ehTerm(term: String): String {
        val colon = term.indexOf(':')
        if (colon <= 0) return term
        val namespace = term.substring(0, colon)
        if (namespace !in SearchTermParser.NAMESPACES) return term
        val value = term.substring(colon + 1)
        // 只有多词值才需要引号；单词值原样更接近用户输入
        return if (value.contains(' ') && !value.startsWith("\"")) "$namespace:\"$value\"" else term
    }

    /**
     * 绅士漫画（wnacg）只有关键词搜索：它的「标签」就是作品信息里那几行文字，
     * 搜索框按标题/作者/标签一起匹配，没有 `female:` 这种语法，也没有语言过滤。
     */
    private fun mapToHtmanga(terms: SearchTerms, raw: String): MappedQuery {
        terms.language?.let {
            return MappedQuery(
                source = ResearchSource.HTMANGA,
                unsupported = UnsupportedQuery(
                    UnsupportedCode.LANGUAGE_FILTER,
                    it,
                    "绅士漫画没有 language: 过滤（语言只在分类里），换 E 或 H 试试",
                ),
            )
        }
        if (terms.negative.isNotEmpty()) {
            return MappedQuery(
                source = ResearchSource.HTMANGA,
                unsupported = UnsupportedQuery(
                    UnsupportedCode.NEGATIVE_TERM,
                    terms.negative.joinToString(" ") { "-$it" },
                    "绅士漫画不支持 -排除，换 E 或 H 试试",
                ),
            )
        }
        val degraded = mutableListOf<String>()
        val words = degradeNamespaces(terms, degraded)
        if (words.isEmpty()) {
            return MappedQuery(
                source = ResearchSource.HTMANGA,
                unsupported = UnsupportedQuery(UnsupportedCode.EMPTY_QUERY, raw, "降级后没有可搜的关键词"),
            )
        }
        val text = words.joinToString(" ")
        val notices = degraded.distinct().map { namespace ->
            "绅士漫画不支持 $namespace: 语法，已按关键词「$text」搜索"
        }
        return MappedQuery(source = ResearchSource.HTMANGA, text = text, notices = notices)
    }

    /** 把 `ns:value` 拆成 `value`，拆掉的命名空间记录进 [degraded]。 */
    private fun degradeNamespaces(
        terms: SearchTerms,
        degraded: MutableList<String>,
    ): List<String> = terms.positive.mapNotNull { term ->
        val colon = term.indexOf(':')
        val namespace = if (colon > 0) term.substring(0, colon) else null
        val value = if (namespace != null) term.substring(colon + 1) else term
        when {
            // 只拆真命名空间且值非空；`female:` 这种残缺写法按普通词原文搜
            namespace != null && namespace in SearchTermParser.NAMESPACES && value.isNotBlank() -> {
                degraded += namespace
                value
            }
            term.isNotBlank() -> term
            else -> null
        }
    }

    private fun mapToNhentai(terms: SearchTerms, raw: String): MappedQuery {
        terms.language?.let {
            return MappedQuery(
                source = ResearchSource.NHENTAI,
                unsupported = UnsupportedQuery(
                    UnsupportedCode.LANGUAGE_FILTER,
                    it,
                    "nhentai 不支持 language: 过滤（没有语言索引），换 E 或 H 试试",
                ),
            )
        }
        if (terms.negative.isNotEmpty()) {
            return MappedQuery(
                source = ResearchSource.NHENTAI,
                unsupported = UnsupportedQuery(
                    UnsupportedCode.NEGATIVE_TERM,
                    terms.negative.joinToString(" ") { "-$it" },
                    "nhentai 不支持 -排除，换 E 或 H 试试",
                ),
            )
        }

        val degraded = mutableListOf<String>()
        val words = degradeNamespaces(terms, degraded)

        if (words.isEmpty()) {
            return MappedQuery(
                source = ResearchSource.NHENTAI,
                unsupported = UnsupportedQuery(UnsupportedCode.EMPTY_QUERY, raw, "降级后没有可搜的关键词"),
            )
        }

        val text = words.joinToString(" ")
        val notices = degraded.distinct().map { namespace ->
            "nhentai 不支持 $namespace: 过滤，已按关键词「$text」搜索"
        }
        return MappedQuery(source = ResearchSource.NHENTAI, text = text, notices = notices)
    }
}
