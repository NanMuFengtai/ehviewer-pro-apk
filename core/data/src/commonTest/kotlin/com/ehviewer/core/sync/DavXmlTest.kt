package com.ehviewer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * multistatus 解析。
 *
 * 三份夹具按各服务端实际回的格式写：Nextcloud 相对 href + 相对 200/404 两个 propstat、
 * 群晖绝对 href、通用服务端带完整 URL + 中文百分号编码。
 */
class DavXmlTest {
    private val nextcloud = """
        <?xml version="1.0"?>
        <d:multistatus xmlns:d="DAV:" xmlns:s="http://sabredav.org/ns" xmlns:oc="http://owncloud.org/ns" xmlns:nc="http://nextcloud.org/ns">
          <d:response>
            <d:href>/remote.php/dav/files/user/ehviewer-pro/</d:href>
            <d:propstat>
              <d:prop>
                <d:resourcetype><d:collection/></d:resourcetype>
                <d:getlastmodified>Fri, 05 Dec 2026 10:00:00 GMT</d:getlastmodified>
                <d:getetag>"abc123"</d:getetag>
              </d:prop>
              <d:status>HTTP/1.1 200 OK</d:status>
            </d:propstat>
            <d:propstat>
              <d:prop><d:getcontentlength/></d:prop>
              <d:status>HTTP/1.1 404 Not Found</d:status>
            </d:propstat>
          </d:response>
          <d:response>
            <d:href>/remote.php/dav/files/user/ehviewer-pro/devices/devA/favorite.jsonl</d:href>
            <d:propstat>
              <d:prop>
                <d:resourcetype/>
                <d:getcontentlength>2048</d:getcontentlength>
                <d:getlastmodified>Fri, 05 Dec 2026 10:01:00 GMT</d:getlastmodified>
                <d:getetag>"def456"</d:getetag>
              </d:prop>
              <d:status>HTTP/1.1 200 OK</d:status>
            </d:propstat>
          </d:response>
        </d:multistatus>
    """.trimIndent()

    @Test
    fun `解析 nextcloud 的目录与文件`() {
        val resources = DavXml.parseMultistatus(nextcloud)
        assertEquals(2, resources.size)

        val dir = resources[0]
        assertTrue(dir.isCollection)
        assertEquals("/remote.php/dav/files/user/ehviewer-pro", dir.path)
        assertEquals("ehviewer-pro", dir.name)
        assertEquals(null, dir.contentLength, "404 的 propstat 不该把长度带进来")
        assertEquals("abc123", dir.etag, "ETag 要去掉引号")

        val file = resources[1]
        assertFalse(file.isCollection)
        assertEquals(2048L, file.contentLength)
        assertEquals("favorite.jsonl", file.name)
        assertEquals("def456", file.etag)
    }

    @Test
    fun `大小写不同的前缀也能解析`() {
        val xml = """
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()
        val resources = DavXml.parseMultistatus(xml)
        assertEquals(1, resources.size)
        assertTrue(resources.single().isCollection)
    }

    @Test
    fun `完全不带命名空间前缀也能解析`() {
        val xml = """
            <multistatus>
              <response>
                <href>/dav/x.txt</href>
                <propstat><prop><getcontentlength>7</getcontentlength></prop></propstat>
              </response>
            </multistatus>
        """.trimIndent()
        val resource = DavXml.parseMultistatus(xml).single()
        assertEquals("/dav/x.txt", resource.path)
        assertEquals(7L, resource.contentLength)
        assertFalse(resource.isCollection)
    }

    @Test
    fun `完整 URL 与中文百分号编码归一路径`() {
        val xml = """
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>https://dav.example.com/dav/%E5%BE%88%E5%A4%AA%E4%B9%8B%E5%AE%B6/favorite.jsonl?a=1</d:href>
                <d:propstat><d:prop><d:getcontentlength>1</d:getcontentlength></d:prop></d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()
        val resource = DavXml.parseMultistatus(xml).single()
        assertEquals("/dav/很太之家/favorite.jsonl", resource.path)
        assertEquals("favorite.jsonl", resource.name)
    }

    @Test
    fun `坏 xml 抛异常而不是静默返回空`() {
        assertTrue(runCatching { DavXml.parseMultistatus("<d:multistatus") }.isFailure)
    }

    @Test
    fun `空响应体返回空列表`() {
        assertTrue(DavXml.parseMultistatus("").isEmpty())
    }

    @Test
    fun `路径归一化`() {
        assertEquals("/a/b", normalizeDavPath("/a/b/"))
        assertEquals("/a/b", normalizeDavPath("a/b"))
        assertEquals("/", normalizeDavPath(""))
        assertEquals("/", normalizeDavPath("https://host"))
        assertEquals("/a/b", normalizeDavPath("https://host/a/b"))
        assertEquals("/x y", normalizeDavPath("/x%20y"))
        assertEquals("/漫画/a", normalizeDavPath("/%E6%BC%AB%E7%94%BB/a"))
    }

    @Test
    fun `百分号解码保留非 ASCII`() {
        assertEquals("abc", percentDecode("abc"))
        assertEquals("很太", percentDecode("%E5%BE%88%E5%A4%AA"))
        // 坏的转义原样保留，不吞字符
        assertEquals("%ZZ", percentDecode("%ZZ"))
        assertEquals("100%", percentDecode("100%"))
    }
}
