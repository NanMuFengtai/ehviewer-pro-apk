package com.ehviewer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.test.runTest

/** 假传输层：把「发了几次、每次什么方法/头」记下来，好断言重试行为。 */
private class FakeTransport(
    private val responder: (DavRequest, Int) -> DavResponse,
) : DavTransport {
    val requests = mutableListOf<DavRequest>()

    override suspend fun execute(request: DavRequest): DavResponse {
        requests += request
        return responder(request, requests.size - 1)
    }

    fun count(method: String) = requests.count { it.method == method }
}

private fun response(status: Int, body: String = "", headers: Map<String, String> = emptyMap()) = DavResponse(status = status, headers = headers, body = body.encodeToByteArray())

class WebDavClientTest {
    private val noSleep: suspend (Long) -> Unit = {}

    private fun client(
        transport: DavTransport,
        baseUrl: String = "https://dav.example.com/ehviewer-pro",
        credentials: DavCredentials? = null,
        sleeps: MutableList<Long> = mutableListOf(),
    ) = WebDavClient(
        baseUrl = baseUrl,
        transport = transport,
        credentials = credentials,
        sleeper = { ms ->
            sleeps += ms
            noSleep(ms)
        },
    )

    @Test
    fun `地址拼接不重复斜杠`() {
        val transport = FakeTransport { _, _ -> response(200) }
        val webDav = client(transport)
        assertEquals("https://dav.example.com/ehviewer-pro/devices/a.jsonl", webDav.urlOf("/devices/a.jsonl"))
        assertEquals("https://dav.example.com/ehviewer-pro/devices/a.jsonl", webDav.urlOf("devices/a.jsonl"))
        assertEquals("https://other/x", webDav.urlOf("https://other/x"))
    }

    @Test
    fun `401 不重试直接失败`() = runTest {
        val transport = FakeTransport { _, _ -> response(401) }
        val error = runCatching {
            WebDavClient("https://dav/x", transport, DavCredentials("u", "p")).list("/")
        }.exceptionOrNull()
        assertTrue(error is DavException)
        assertEquals(DavException.Kind.UNAUTHORIZED, (error as DavException).kind)
        assertTrue(!error.retriable)
        assertEquals(1, transport.requests.size, "密码错重试只会让服务端封 IP")
    }

    @Test
    fun `500 重试到上限再抛`() = runTest {
        val transport = FakeTransport { _, _ -> response(500) }
        val sleeps = mutableListOf<Long>()
        val error = runCatching { client(transport, sleeps = sleeps).get("/a") }.exceptionOrNull()
        assertEquals(DavException.Kind.SERVER, (error as DavException).kind)
        assertEquals(4, transport.requests.size)
        assertEquals(listOf(1000L, 2000L, 4000L), sleeps, "指数退避")
    }

    @Test
    fun `500 两次后成功`() = runTest {
        val transport = FakeTransport { _, index ->
            if (index < 2) response(500) else response(200, "ok")
        }
        val body = client(transport).get("/a")
        assertEquals("ok", body.decodeToString())
        assertEquals(3, transport.requests.size)
    }

    @Test
    fun `429 按 Retry-After 等待`() = runTest {
        val transport = FakeTransport { _, index ->
            if (index == 0) response(429, headers = mapOf("retry-after" to "7")) else response(200, "ok")
        }
        val sleeps = mutableListOf<Long>()
        val body = client(transport, sleeps = sleeps).get("/a")
        assertEquals("ok", body.decodeToString())
        assertEquals(listOf(7_000L), sleeps)
    }

    @Test
    fun `网络异常收敛成 NETWORK 并重试`() = runTest {
        val transport = FakeTransport { _, index ->
            if (index == 0) throw IllegalStateException("connection reset") else response(200, "ok")
        }
        val body = client(transport).get("/a")
        assertEquals("ok", body.decodeToString())
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun `网络异常重试耗尽抛 NETWORK`() = runTest {
        val transport = FakeTransport { _, _ -> throw IllegalStateException("timeout") }
        val error = runCatching { client(transport).get("/a") }.exceptionOrNull()
        assertEquals(DavException.Kind.NETWORK, (error as DavException).kind)
        assertEquals(4, transport.requests.size)
    }

    @Test
    fun `上传校验发现截断就报协议错`() = runTest {
        val payload = "0123456789".encodeToByteArray()
        val transport = FakeTransport { request, _ ->
            when (request.method) {
                "PUT" -> response(201)
                // 服务端只存了前 4 个字节
                else -> DavResponse(200, emptyMap(), "0123".encodeToByteArray())
            }
        }
        val error = runCatching { client(transport).put("/a.bin", payload, verify = true) }.exceptionOrNull()
        assertEquals(DavException.Kind.PROTOCOL, (error as DavException).kind)
    }

    @Test
    fun `上传校验通过时不报错`() = runTest {
        val payload = "0123".encodeToByteArray()
        val transport = FakeTransport { request, _ ->
            if (request.method == "PUT") response(201) else DavResponse(200, emptyMap(), payload)
        }
        client(transport).put("/a.bin", payload, verify = true)
        assertEquals(1, transport.count("PUT"))
        assertEquals(1, transport.count("GET"))
    }

    @Test
    fun `建目录逐级 MKCOL 且容忍 405`() = runTest {
        val transport = FakeTransport { request, _ ->
            when {
                request.url.endsWith("/devices") -> response(201)
                request.url.endsWith("/devA") -> response(405) // 已存在
                else -> response(201)
            }
        }
        client(transport).ensureCollection("/devices/devA")
        // 逐级建：先 /devices 再 /devices/devA，已存在的（405）不算失败
        assertEquals(
            listOf("/devices", "/devices/devA"),
            transport.requests.map { it.url.removePrefix("https://dav.example.com/ehviewer-pro") },
        )
    }

    @Test
    fun `PROPFIND 带 Depth 与 DAV 请求体`() = runTest {
        val transport = FakeTransport { _, _ ->
            response(207, """<d:multistatus xmlns:d="DAV:"></d:multistatus>""")
        }
        client(transport).list("/devices/devA", depth = 1)
        val request = transport.requests.single()
        assertEquals("1", request.headers["Depth"])
        assertTrue(request.body!!.decodeToString().contains("propfind"))
        assertEquals("identity", request.headers["Accept-Encoding"])
    }

    @Test
    fun `带凭据时加 Basic 认证头`() = runTest {
        val transport = FakeTransport { _, _ -> response(200) }
        client(transport, credentials = DavCredentials("user", "pass")).get("/a")
        assertEquals("Basic dXNlcjpwYXNz", transport.requests.single().headers["Authorization"])
    }

    @Test
    fun `没有凭据就不发认证头`() = runTest {
        val transport = FakeTransport { _, _ -> response(200) }
        client(transport).get("/a")
        assertTrue(transport.requests.single().headers["Authorization"] == null)
    }

    @Test
    fun `删除不存在的文件当成功`() = runTest {
        val transport = FakeTransport { _, _ -> response(404) }
        client(transport).delete("/gone")
        assertEquals(1, transport.count("DELETE"))
    }

    @Test
    fun `非 http 地址直接拒`() {
        val transport = FakeTransport { _, _ -> response(200) }
        val error = runCatching { WebDavClient("ftp://x/y", transport) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `GET 404 抛 NOT_FOUND`() = runTest {
        val transport = FakeTransport { _, _ -> response(404) }
        val error = runCatching { client(transport).get("/missing") }.exceptionOrNull()
        assertEquals(DavException.Kind.NOT_FOUND, (error as DavException).kind)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `base64 编码正确`() {
        assertEquals("", base64(ByteArray(0)))
        assertEquals("Zg==", base64("f".encodeToByteArray()))
        assertEquals("Zm8=", base64("fo".encodeToByteArray()))
        assertEquals("Zm9v", base64("foo".encodeToByteArray()))
        assertEquals("Zm9vYmFy", base64("foobar".encodeToByteArray()))
        assertEquals("5b6I5aSq", base64("很太".encodeToByteArray()))
    }

    @Test
    fun `POST 之类不支持的方法不会静默成功`() = runTest {
        val transport = FakeTransport { _, _ -> response(405) }
        val error = runCatching { client(transport).get("/a") }.exceptionOrNull()
        if (error == null) fail("405 应该报错")
        assertEquals(DavException.Kind.PROTOCOL, (error as DavException).kind)
    }
}
