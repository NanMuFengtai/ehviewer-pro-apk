package com.ehviewer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * URL 拼接、编码、重定向解析。
 *
 * 这些规则写错的后果都很隐蔽：编码漏了 `#` 是请求被截断、重定向解析错是 404 或死循环。
 * 真实用户用的是 Nextcloud / 群晖 / 坚果云，它们在这三件事上各有一版，所以必须逐条钉。
 */
class DavUrlTest {
    @Test
    fun `普通路径原样保留`() {
        assertEquals("/ehviewer-pro/devices/a/ops.jsonl", DavUrl.encodePath("/ehviewer-pro/devices/a/ops.jsonl"))
        assertEquals("abc-._~", DavUrl.encodePath("abc-._~"))
    }

    @Test
    fun `空格和中文按 UTF-8 编成百分号`() {
        assertEquals("a%20b", DavUrl.encodePath("a b"))
        assertEquals("%E6%97%A5%E6%9C%AC", DavUrl.encodePath("日本"))
        assertEquals("/%E5%90%8C%E6%AD%A5/x.jsonl", DavUrl.encodePath("/同步/x.jsonl"))
    }

    @Test
    fun `会被当成 URL 语法的字符一律编码`() {
        assertEquals("a%23b", DavUrl.encodePath("a#b"), "# 不编会被当成 fragment，路径被截断")
        assertEquals("a%25b", DavUrl.encodePath("a%b"), "% 不编会被服务端二次解码")
        assertEquals("a%2Bb", DavUrl.encodePath("a+b"))
        assertEquals("a%26b", DavUrl.encodePath("a&b"))
        assertEquals("a%3Fb", DavUrl.encodePath("a?b"))
        assertEquals("a%3Db", DavUrl.encodePath("a=b"))
        assertEquals("a%22b", DavUrl.encodePath("a\"b"))
    }

    @Test
    fun `编码是逐字节的，多字节字符不会拆坏`() {
        // 一个汉字 3 字节，一个 emoji 4 字节：都要完整编出来
        assertEquals("%E4%B8%AD", DavUrl.encodePath("中"))
        assertEquals("%F0%9F%98%80", DavUrl.encodePath("😀"))
    }

    @Test
    fun `绝对地址判断`() {
        assertTrue(DavUrl.isAbsolute("https://dav.example.com/x"))
        assertTrue(DavUrl.isAbsolute("HTTP://dav.example.com/x"))
        assertFalse(DavUrl.isAbsolute("/x/y"))
        assertFalse(DavUrl.isAbsolute("x/y"))
        assertFalse(DavUrl.isAbsolute("ftp://x"))
    }

    @Test
    fun `origin 保留端口`() {
        assertEquals("https://host:8443", DavUrl.originOf("https://host:8443/a/b"))
        assertEquals("https://host", DavUrl.originOf("https://host/a"))
        assertEquals("https://host", DavUrl.originOf("https://host"))
        assertEquals("", DavUrl.originOf("/a/b"))
    }

    @Test
    fun `Location 是绝对地址时直接用`() {
        assertEquals(
            "https://other.example.com/x/y",
            DavUrl.resolve("https://dav.example.com/a/b", "https://other.example.com/x/y"),
        )
    }

    @Test
    fun `Location 是协议相对时补上 scheme`() {
        assertEquals(
            "https://cdn.example.com/x",
            DavUrl.resolve("https://dav.example.com/a/b", "//cdn.example.com/x"),
        )
    }

    @Test
    fun `Location 是根相对时换成同源路径`() {
        assertEquals(
            "https://dav.example.com/new/path",
            DavUrl.resolve("https://dav.example.com/a/b/c.jsonl", "/new/path"),
        )
        assertEquals(
            "https://host:8443/new",
            DavUrl.resolve("https://host:8443/a/b", "/new"),
        )
    }

    @Test
    fun `Location 是路径相对时相对当前目录`() {
        // base 是文件 → 退到它所在的目录
        assertEquals(
            "https://dav.example.com/a/b/other.jsonl",
            DavUrl.resolve("https://dav.example.com/a/b/c.jsonl", "other.jsonl"),
        )
        // base 是目录（带尾斜杠）→ 直接在它下面
        assertEquals(
            "https://dav.example.com/a/b/other.jsonl",
            DavUrl.resolve("https://dav.example.com/a/b/", "other.jsonl"),
        )
    }

    @Test
    fun `空 Location 原样返回`() {
        assertEquals("https://h/a", DavUrl.resolve("https://h/a", ""))
    }

    @Test
    fun `点段会被规范化`() {
        // base 目录是 /a/b/，往上两级就回到根
        assertEquals(
            "https://h/mirror/x.jsonl",
            DavUrl.resolve("https://h/a/b/c.jsonl", "../../mirror/x.jsonl"),
        )
        assertEquals("https://h/a/b", DavUrl.normalize("https://h/a/./b"))
        assertEquals("https://h/a/", DavUrl.normalize("https://h/a/b/../"), "原路径以斜杠结尾，规范化后保留")
        // 查询串要保住
        assertEquals("https://h/a/b?x=1", DavUrl.normalize("https://h/a/./b?x=1"))
        // 退到根了再 .. 就停住，不越界
        assertEquals("https://h/a", DavUrl.normalize("https://h/../a"))
    }
}
