package com.ehviewer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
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
    fun `405 有专门的错误类型和文案`() = runTest {
        val transport = FakeTransport { _, _ -> response(405) }
        val error = runCatching { client(transport).get("/a") }.exceptionOrNull()
        val dav = error as DavException
        assertEquals(DavException.Kind.METHOD_NOT_ALLOWED, dav.kind)
        assertTrue(dav.message.orEmpty().contains("不是 WebDAV"), "文案要指向「地址可能填错」：${dav.message}")
    }

    // ---- 兼容性：子路径、编码、重定向、状态码、认证 ----

    @Test
    fun `服务器地址带子路径时拼接不吃掉也不重复`() {
        val transport = FakeTransport { _, _ -> response(200) }
        val webDav = client(transport, baseUrl = "https://host/dav/user/files/eh")
        assertEquals("https://host/dav/user/files/eh/devices/a.jsonl", webDav.urlOf("/devices/a.jsonl"))
        assertEquals("https://host/dav/user/files/eh/devices/a.jsonl", webDav.urlOf("devices/a.jsonl"))
        // 结尾多写了斜杠也不能拼出双斜杠
        assertEquals(
            "https://host/dav/user/files/eh/x",
            client(transport, baseUrl = "https://host/dav/user/files/eh/").urlOf("x"),
        )
    }

    @Test
    fun `urlOf 对路径做百分号编码`() {
        val transport = FakeTransport { _, _ -> response(200) }
        val webDav = client(transport)
        assertEquals(
            "https://dav.example.com/ehviewer-pro/%E5%90%8C%E6%AD%A5/a%20b.jsonl",
            webDav.urlOf("/同步/a b.jsonl"),
        )
        assertEquals(
            "https://dav.example.com/ehviewer-pro/a%23b",
            webDav.urlOf("a#b"),
            "# 必须编码，否则请求路径被截断",
        )
        // 绝对地址原样透传（编码由调用方负责）
        assertEquals("https://other/x%20y", webDav.urlOf("https://other/x%20y"))
    }

    @Test
    fun `302 会跟随重定向`() = runTest {
        val transport = FakeTransport { _, i ->
            if (i == 0) response(302, headers = mapOf("Location" to "https://dav.example.com/mirror/x.jsonl")) else response(200, "ok")
        }
        val body = client(transport).get("devices/a/ops.jsonl").decodeToString()
        assertEquals("ok", body)
        assertEquals(2, transport.requests.size)
        assertEquals("https://dav.example.com/mirror/x.jsonl", transport.requests[1].url)
    }

    @Test
    fun `跟随重定向时方法和方法体都保持（PUT 不降级成 GET）`() = runTest {
        val payload = "日志内容".encodeToByteArray()
        val transport = FakeTransport { _, i ->
            if (i == 0) response(301, headers = mapOf("Location" to "/mirror/ops.jsonl")) else response(201)
        }
        client(transport).put("devices/a/ops.jsonl", payload)
        assertEquals(2, transport.requests.size)
        assertEquals("PUT", transport.requests[0].method)
        assertEquals("PUT", transport.requests[1].method, "301 之后必须还是 PUT")
        assertTrue(payload.contentEquals(transport.requests[1].body), "请求体不能丢")
        assertEquals("https://dav.example.com/mirror/ops.jsonl", transport.requests[1].url)
    }

    @Test
    fun `相对 Location 会解析成绝对地址并去掉点段`() = runTest {
        val transport = FakeTransport { _, i ->
            if (i == 0) response(302, headers = mapOf("Location" to "../mirror/x.jsonl")) else response(200, "ok")
        }
        client(transport).get("devices/a/ops.jsonl")
        // base: https://dav.example.com/ehviewer-pro/devices/a/ops.jsonl → 目录 .../devices/a/
        // ../mirror/x.jsonl → .../devices/mirror/x.jsonl
        assertEquals("https://dav.example.com/ehviewer-pro/devices/mirror/x.jsonl", transport.requests[1].url)
    }

    @Test
    fun `重定向超过上限报明确错误`() = runTest {
        val transport = FakeTransport { _, _ -> response(302, headers = mapOf("Location" to "/loop")) }
        val error = runCatching { client(transport).get("a") }.exceptionOrNull()
        val dav = error as DavException
        assertEquals(DavException.Kind.PROTOCOL, dav.kind)
        assertTrue(dav.message.orEmpty().contains("重定向"), "文案要说清是重定向循环：${dav.message}")
    }

    @Test
    fun `没有 Location 的重定向不跟，原样返回`() = runTest {
        val transport = FakeTransport { _, _ -> response(302) }
        val error = runCatching { client(transport).get("a") }.exceptionOrNull()
        assertEquals(DavException.Kind.PROTOCOL, (error as DavException).kind)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `409 与 423 与 507 各有自己的文案`() = runTest {
        val cases = listOf(409 to "父目录", 423 to "锁定", 507 to "空间不足")
        cases.forEach { (status, keyword) ->
            val transport = FakeTransport { _, _ -> response(status) }
            val error = runCatching { client(transport).get("a") }.exceptionOrNull()
            val dav = error as DavException
            assertTrue(dav.message.orEmpty().contains(keyword), "$status 的文案应含「$keyword」，实际：${dav.message}")
        }
    }

    @Test
    fun `409 抛 CONFLICT、423 抛 LOCKED、507 抛 INSUFFICIENT_STORAGE`() = runTest {
        val expected = mapOf(
            409 to DavException.Kind.CONFLICT,
            423 to DavException.Kind.LOCKED,
            507 to DavException.Kind.INSUFFICIENT_STORAGE,
        )
        expected.forEach { (status, kind) ->
            val transport = FakeTransport { _, _ -> response(status) }
            val error = runCatching { client(transport).get("a") }.exceptionOrNull()
            assertEquals(kind, (error as DavException).kind, "HTTP $status")
        }
    }

    @Test
    fun `Basic 认证头`() = runTest {
        val transport = FakeTransport { _, _ -> response(200, "ok") }
        client(transport, credentials = DavCredentials("user", "pass")).get("a")
        assertEquals("Basic dXNlcjpwYXNz", transport.requests[0].headers["Authorization"])
    }

    @Test
    fun `Bearer 认证头且不混入 Basic`() = runTest {
        val transport = FakeTransport { _, _ -> response(200, "ok") }
        client(transport, credentials = DavCredentials("user", "pass", token = "tok-123")).get("a")
        assertEquals("Bearer tok-123", transport.requests[0].headers["Authorization"], "有 token 就不该再带 Basic")
    }

    @Test
    fun `凭据的 toString 不泄露密码和 token`() {
        val basic = DavCredentials("user", "super-secret")
        val bearer = DavCredentials(token = "tok-secret")
        assertTrue(!basic.toString().contains("super-secret"), "toString 泄露了密码：$basic")
        assertTrue(!bearer.toString().contains("tok-secret"), "toString 泄露了 token：$bearer")
        assertTrue(basic.isPresent)
        assertTrue(bearer.isPresent)
        assertTrue(!DavCredentials().isPresent)
    }
}
