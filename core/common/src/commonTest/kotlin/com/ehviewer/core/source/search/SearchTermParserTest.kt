package com.ehviewer.core.source.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 共用的搜索词解析。换源重搜要求三个站对同一个输入的理解一致，
 * 所以这里的用例直接对着规则表写，不依赖任何源实现。
 */
class SearchTermParserTest {

    @Test
    fun parsesPlainWord() {
        assertEquals(SearchTerms(positive = listOf("big")), SearchTermParser.parse("  Big  "))
    }

    @Test
    fun splitsMultipleWords() {
        assertEquals(
            SearchTerms(positive = listOf("big", "breasts")),
            SearchTermParser.parse("big   breasts"),
        )
    }

    @Test
    fun extractsNegativeTerms() {
        assertEquals(
            SearchTerms(positive = listOf("big", "breasts"), negative = listOf("ahegao")),
            SearchTermParser.parse("big breasts -ahegao"),
        )
    }

    // 整条查询就是一条命名空间词时，冒号后的空格属于标签值，不能拆
    @Test
    fun keepsSpacesInsideNamespacedValue() {
        assertEquals(
            SearchTerms(positive = listOf("female:sole female")),
            SearchTermParser.parse("female:sole female"),
        )
        assertEquals(
            SearchTerms(positive = listOf("series:love live")),
            SearchTermParser.parse("series:love live"),
        )
    }

    @Test
    fun parsesSimpleNamespace() {
        assertEquals(
            SearchTerms(positive = listOf("artist:fei")),
            SearchTermParser.parse("ARTIST:FEI"),
        )
    }

    @Test
    fun extractsLanguage() {
        assertEquals(
            SearchTerms(language = "chinese"),
            SearchTermParser.parse("language:chinese"),
        )
    }

    // 一条查询里既有语言又有别的词：语言单独拿出来，剩下的照常分词
    @Test
    fun keepsLanguageWithOtherTerms() {
        assertEquals(
            SearchTerms(positive = listOf("big"), negative = listOf("ahegao"), language = "chinese"),
            SearchTermParser.parse("big language:chinese -ahegao"),
        )
    }

    // 给了已知语言集合时，不像语言码的整串退回分词：
    // "language:chinese big" 不是语言代码，而是「语言 chinese + 词 big」
    @Test
    fun fallsBackWhenLanguageValueIsNotKnown() {
        val terms = SearchTermParser.parse(
            "language:chinese big",
            knownLanguages = setOf("chinese", "english"),
        )
        assertEquals(SearchTerms(positive = listOf("big"), language = "chinese"), terms)
    }

    @Test
    fun treatsUnderscoreAsSpace() {
        assertEquals(
            SearchTerms(positive = listOf("love live")),
            SearchTermParser.parse("love_live"),
        )
    }

    @Test
    fun emptyInputGivesEmptyTerms() {
        assertEquals(SearchTerms(), SearchTermParser.parse(""))
        assertEquals(SearchTerms(), SearchTermParser.parse("   "))
        assertEquals(true, SearchTermParser.parse("").isEmpty)
    }

    // 未知命名空间不当标签解析，原样当一个词（各站自己决定要不要吃）
    @Test
    fun unknownNamespaceIsPlainTerm() {
        assertEquals(
            SearchTerms(positive = listOf("foo:bar")),
            SearchTermParser.parse("foo:bar"),
        )
    }

    // 冒号超过一个就不做「整串是一条命名空间词」的判断，回到空格分词
    @Test
    fun multipleColonsFallBackToTokenizing() {
        assertEquals(
            SearchTerms(positive = listOf("female:sole", "female:female")),
            SearchTermParser.parse("female:sole female:female"),
        )
    }

    @Test
    fun loneDashIsNotNegative() {
        val terms = SearchTermParser.parse("- x")
        assertEquals(emptyList(), terms.negative)
        assertEquals(listOf("-", "x"), terms.positive)
    }

    @Test
    fun recognizesGalleryId() {
        assertEquals(4380650L, SearchTermParser.looksLikeGalleryId("4380650"))
        assertEquals(4380650L, SearchTermParser.looksLikeGalleryId(" 4380650 "))
        // 5 位也算编号（hitomi 有 5 位的旧 id）
        assertEquals(43806L, SearchTermParser.looksLikeGalleryId("43806"))
        // 太短、太长、带字母都不算编号
        assertNull(SearchTermParser.looksLikeGalleryId("1234"))
        assertNull(SearchTermParser.looksLikeGalleryId("12345678901"))
        assertNull(SearchTermParser.looksLikeGalleryId("43806a"))
        assertNull(SearchTermParser.looksLikeGalleryId("big breasts"))
    }
}
