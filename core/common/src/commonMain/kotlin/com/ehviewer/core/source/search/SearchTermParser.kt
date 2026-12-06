package com.ehviewer.core.source.search

/**
 * 一次文本搜索拆出来的结构。
 *
 * [positive] 里的词条保持用户输入的顺序；带命名空间的词条形如 `female:big breasts`，
 * 冒号后的部分可能含空格，**不能**再按空格拆。
 */
data class SearchTerms(
    val positive: List<String> = emptyList(),
    val negative: List<String> = emptyList(),
    val language: String? = null,
) {
    val isEmpty: Boolean get() = positive.isEmpty() && negative.isEmpty() && language == null
}

/**
 * 各站共用的搜索词解析（纯函数，Android / iOS 同源）。
 *
 * 规则与 hitomi 现有实现一致，抽出来是因为换源重搜要把同一个词在三个站之间映射：
 *
 * - 整条查询就是一条命名空间词时（`female:sole female`、`artist:fei`），空格属于标签本身；
 *   但整串里出现 `-排除` 或不止一个冒号时退回空格分词。
 * - `-term` 是排除；`_` 当空格；大小写不敏感（返回小写形态）。
 * - `language:xx` 单独拿出来，交给各站自己校验支持与否
 *   （[knownLanguages] 给了集合时，整条查询里的语言值不在集合内会退回空格分词，
 *   这样 `language:chinese big` 仍然被理解成「语言 chinese + 词 big」）。
 *
 * 注意：解析只负责「切词」，不判断站点是否支持某个命名空间——那是换源映射的活。
 */
object SearchTermParser {

    /** 目前约定认识的命名空间；各站可以传自己的子集。 */
    val NAMESPACES: Set<String> = setOf(
        "tag",
        "artist",
        "female",
        "male",
        "series",
        "parody",
        "character",
        "group",
        "language",
        "uploader",
        "reclass",
    )

    private val WHITESPACE = Regex("""\s+""")

    /** 编号只认 5～10 位纯数字，避免把 `big 2` 这种也当编号。 */
    fun looksLikeGalleryId(text: String): Long? {
        val value = text.trim()
        if (value.length !in 5..10) return null
        if (!value.all { it.isDigit() }) return null
        return value.toLongOrNull()
    }

    fun parse(
        text: String,
        namespaces: Set<String> = NAMESPACES,
        knownLanguages: Set<String>? = null,
    ): SearchTerms {
        val trimmed = text.trim().lowercase()
        if (trimmed.isEmpty()) return SearchTerms()

        val tokens = trimmed.split(WHITESPACE).filter { it.isNotBlank() }
        val hasNegative = tokens.any { it.length > 1 && it.startsWith('-') }

        // 整条查询就是一条命名空间词时，空格属于标签本身：
        // `female:sole female`、`artist:fei`、`language:chinese`。
        if (!hasNegative && trimmed.count { it == ':' } == 1) {
            val namespace = trimmed.substringBefore(':').trim()
            val value = trimmed.substringAfter(':').trim().replace('_', ' ')
            if (namespace in namespaces && value.isNotEmpty()) {
                if (namespace == "language") {
                    // 语言值是否合法由调用方给；不合法就退回空格分词，
                    // 别把「language:chinese big」整串当语言代码。
                    if (knownLanguages == null || value in knownLanguages) {
                        return SearchTerms(language = value)
                    }
                } else {
                    return SearchTerms(positive = listOf("$namespace:$value"))
                }
            }
        }

        val positive = mutableListOf<String>()
        val negative = mutableListOf<String>()
        var language: String? = null
        tokens.forEach { raw ->
            val term = raw.replace('_', ' ')
            when {
                term.startsWith("language:") -> {
                    val value = term.substringAfter(':').trim()
                    if (value.isNotEmpty()) language = value
                }
                term.startsWith("-") && term.length > 1 -> negative += term.substring(1)
                else -> positive += term
            }
        }
        return SearchTerms(positive = positive, negative = negative, language = language)
    }
}
