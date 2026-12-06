package com.ehviewer.core.sync

import java.net.HttpURLConnection
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/**
 * 对**真实 HTTP** 跑一轮同步，服务是 `tools/webdav-test-server/server.py`。
 *
 * 起服务：
 * ```
 * python3 tools/webdav-test-server/server.py --port 18080
 * ```
 * 或者给 `WEBDAV_TEST_URL` 指到别的地址。服务不在时整类跳过，不让普通单测变红；
 * CI 里会先起服务再跑，所以那里是真绿。
 */
class WebDavEndToEndTest {
    private val baseUrl = (System.getenv("WEBDAV_TEST_URL") ?: "http://127.0.0.1:18080").trimEnd('/')

    // ---- 服务控制 ----

    private val plainHttp = java.net.http.HttpClient.newBuilder()
        .connectTimeout(java.time.Duration.ofSeconds(3))
        .build()

    private fun http(method: String, path: String, body: String? = null, headers: Map<String, String> = emptyMap()): Pair<Int, String> {
        val publisher = body?.let { java.net.http.HttpRequest.BodyPublishers.ofString(it) }
            ?: java.net.http.HttpRequest.BodyPublishers.noBody()
        val builder = java.net.http.HttpRequest.newBuilder(java.net.URI.create(baseUrl + path))
            .method(method, publisher)
        headers.forEach { (k, v) -> builder.header(k, v) }
        if (body != null) builder.header("Content-Type", "application/json")
        val response = plainHttp.send(builder.build(), java.net.http.HttpResponse.BodyHandlers.ofString())
        return response.statusCode() to response.body()
    }

    private fun serverAlive(): Boolean = runCatching { http("GET", "/__health").first == 200 }.getOrDefault(false)

    private fun reset() {
        assertEquals(200, http("POST", "/__reset").first)
    }

    private fun inject(json: String) {
        assertEquals(200, http("POST", "/__control", json).first)
    }

    private fun skipWithoutServer(): Boolean {
        if (serverAlive()) return false
        println("跳过 WebDavEndToEndTest：$baseUrl 上没有测试服务（python3 tools/webdav-test-server/server.py --port 18080）")
        return true
    }

    // ---- 真实 HTTP transport ----
    //
    // HttpURLConnection 只允许标准方法，MKCOL/PROPFIND 会抛 ProtocolException；
    // JDK 的 HttpClient 支持任意方法名，这里用它在 JVM 上发真请求。
    private inner class HttpDavTransport : DavTransport {
        private val http = java.net.http.HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(5))
            .build()

        override suspend fun execute(request: DavRequest): DavResponse = withContext(Dispatchers.IO) {
            val publisher = request.body?.let { java.net.http.HttpRequest.BodyPublishers.ofByteArray(it) }
                ?: java.net.http.HttpRequest.BodyPublishers.noBody()
            val builder = java.net.http.HttpRequest.newBuilder(java.net.URI.create(request.url))
                .method(request.method, publisher)
            request.headers.forEach { (key, value) ->
                // HTTP 协议层自己管的头不能让用户代码 set，否则 HttpClient 直接拒绝
                if (key.lowercase() !in setOf("content-length", "host", "connection")) {
                    builder.header(key, value)
                }
            }
            val response = http.send(builder.build(), java.net.http.HttpResponse.BodyHandlers.ofByteArray())
            DavResponse(
                status = response.statusCode(),
                headers = response.headers().map().mapValues { (_, v) -> v.joinToString(", ") },
                body = response.body(),
            )
        }
    }

    private fun client() = WebDavClient(
        baseUrl = baseUrl,
        transport = HttpDavTransport(),
        sleeper = {},
        maxAttempts = 4,
        baseDelayMs = 1,
    )

    private fun engine(store: FakeStore, device: String, maxSeq: Long = 0, options: SyncOptions = SyncOptions()) = SyncEngine(
        client = client(),
        source = store,
        sink = store,
        deviceId = device,
        options = options,
        now = { 1_000_000L },
        localLog = SyncLocalLog(),
    ).let { it to maxSeq }

    // ---- 场景 ----

    @Test
    fun `首次同步真的写到服务端`() = runTest {
        if (skipWithoutServer()) return@runTest
        reset()
        val store = FakeStore().apply {
            put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 111))
            put(SyncEntity.GALLERY, "eh", 100, mapOf("title" to "标题"))
        }
        val report = client().let { c ->
            SyncEngine(c, store, store, "devA", now = { 1_000_000L }, localLog = SyncLocalLog()).sync(0)
        }
        assertEquals(2, report.pushedOps)
        val (code, state) = http("GET", "/__state")
        assertEquals(200, code)
        assertTrue(state.contains("/ehviewer-pro/devices/devA/ops.jsonl"), "远端应该多出设备 A 的日志：$state")
    }

    @Test
    fun `第二台设备能拉到第一台的收藏并推自己的`() = runTest {
        if (skipWithoutServer()) return@runTest
        reset()
        val a = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 111)) }
        SyncEngine(client(), a, a, "devA", now = { 1_000_000L }, localLog = SyncLocalLog()).sync(0)

        val b = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 200, mapOf("time" to 222)) }
        val reportB = SyncEngine(client(), b, b, "devB", now = { 1_000_000L }, localLog = SyncLocalLog()).sync(0)
        assertTrue(b.has(SyncEntity.FAVORITE, "eh", 100), "B 应该拉到 A 的收藏")
        assertTrue(b.has(SyncEntity.FAVORITE, "eh", 200))
        assertEquals(2, reportB.devices)

        // A 再同步一次，应该能看到 B 的那条
        val a2 = FakeStore()
        SyncEngine(client(), a2, a2, "devA", now = { 1_000_000L }, localLog = SyncLocalLog()).sync(0)
        assertTrue(a2.has(SyncEntity.FAVORITE, "eh", 100))
        assertTrue(a2.has(SyncEntity.FAVORITE, "eh", 200))
    }

    @Test
    fun `两台设备改同一本会进冲突报告`() = runTest {
        if (skipWithoutServer()) return@runTest
        reset()
        val a = FakeStore().apply { put(SyncEntity.GALLERY, "eh", 7, mapOf("title" to "A 改的")) }
        SyncEngine(client(), a, a, "devA", now = { 1_000_000L }, localLog = SyncLocalLog()).sync(0)

        // 伪造设备 B 改了同一个 key、seq 更大
        val (_, state) = http("GET", "/__state")
        assertTrue(state.contains("devA/ops.jsonl"))
        val path = "/ehviewer-pro/devices/devA/ops.jsonl"
        val (code, text) = http("GET", path)
        assertEquals(200, code)
        val ops = SyncCodec.decodeAll(text).ops.toMutableList()
        val target = ops.first { it.k == gallerySyncKey("eh", 7) }
        ops += target.copy(seq = target.seq + 100, dev = "devB", d = SyncLocalLog.toJsonObject(mapOf("title" to "B 改的")))
        // 先建目录再写文件，否则服务端按 WebDAV 规范回 409
        http("MKCOL", "/ehviewer-pro/devices/devB")
        assertEquals(201, http("PUT", "/ehviewer-pro/devices/devB/ops.jsonl", SyncCodec.encodeAll(ops)).first)

        val store = FakeStore()
        val report = SyncEngine(client(), store, store, "devC", now = { 1_000_000L }, localLog = SyncLocalLog()).sync(0)
        assertTrue(report.conflicts.isNotEmpty(), "同 key 两条不同来源应该报冲突")
    }

    @Test
    fun `删除会变成墓碑并同步到另一台`() = runTest {
        if (skipWithoutServer()) return@runTest
        reset()
        val a = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 300, mapOf("time" to 333)) }
        // 墓碑要靠「同一个引擎实例的第二次同步」才会生成：新实例没有 lastSynced，
        // 只会把本地现状当新增推，不知道远端那条该删。
        val engineA = SyncEngine(client(), a, a, "devA", now = { 1_000_000L }, localLog = SyncLocalLog())
        engineA.sync(0)

        val b = FakeStore()
        SyncEngine(client(), b, b, "devB", now = { 1_000_000L }, localLog = SyncLocalLog()).sync(0)
        assertTrue(b.has(SyncEntity.FAVORITE, "eh", 300))

        // A 删掉，同一个引擎再同步 → 推墓碑
        a.remove(SyncEntity.FAVORITE, "eh", 300)
        val reportA = engineA.sync(0)
        assertTrue(reportA.tombstones >= 1, "删除应该产生墓碑，实际 ${reportA.tombstones}")

        // C 是干净设备，只拉，应该看不到这条
        val c = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 300, mapOf("time" to 333)) }
        val reportC = SyncEngine(client(), c, c, "devC", now = { 1_000_000L }, localLog = SyncLocalLog()).sync(0)
        assertFalse(c.has(SyncEntity.FAVORITE, "eh", 300), "墓碑应该把这条删掉")
        assertTrue(reportC.tombstones >= 1)
    }

    @Test
    fun `429 两次后重试成功`() = runTest {
        if (skipWithoutServer()) return@runTest
        reset()
        inject("""{"fail_method":"PROPFIND","fail_times":2,"fail_status":429,"retry_after":0}""")
        val store = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 400, mapOf("time" to 444)) }
        // 不抛异常就说明退避重试生效了
        val report = SyncEngine(client(), store, store, "devA", now = { 1_000_000L }, localLog = SyncLocalLog()).sync(0)
        assertTrue(report.pushedOps >= 0)
        val (_, state) = http("GET", "/__state")
        assertTrue(state.contains("devA/ops.jsonl"), "限流过后最终应该写成功：$state")
    }

    @Test
    fun `503 两次后重试成功`() = runTest {
        if (skipWithoutServer()) return@runTest
        reset()
        inject("""{"fail_method":"PUT","fail_times":2,"fail_status":503}""")
        val store = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 500, mapOf("time" to 555)) }
        SyncEngine(client(), store, store, "devA", now = { 1_000_000L }, localLog = SyncLocalLog()).sync(0)
        val (_, state) = http("GET", "/__state")
        assertTrue(state.contains("devA/ops.jsonl"), "5xx 重试后应该落盘：$state")
    }

    @Test
    fun `三种 XML 前缀都能解析`() = runTest {
        if (skipWithoutServer()) return@runTest
        for (prefix in listOf("d", "D", "none")) {
            reset()
            inject("""{"prefix":"$prefix"}""")
            // 先写一份，让 list 有内容
            val store = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 600, mapOf("time" to 666)) }
            SyncEngine(client(), store, store, "devA", now = { 1_000_000L }, localLog = SyncLocalLog()).sync(0)

            val children = client().list("ehviewer-pro/devices", depth = 1)
            assertTrue(
                children.any { it.path.endsWith("/devA") && it.isCollection },
                "prefix=$prefix 时应该解析出 devA 目录，实际 $children",
            )
        }
    }

    @Test
    fun `慢响应不会把同步搞挂`() = runTest {
        if (skipWithoutServer()) return@runTest
        reset()
        inject("""{"slow_ms":50}""")
        val store = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 700, mapOf("time" to 777)) }
        val report = SyncEngine(client(), store, store, "devA", now = { 1_000_000L }, localLog = SyncLocalLog()).sync(0)
        assertEquals(1, report.pushedOps)
    }

    // ---- 假的本地库（和 SyncEngineTest 同构，测试文件之间不共享 private 类） ----

    private class FakeStore : SyncSource, SyncSink {
        private val data = mutableMapOf<String, MutableMap<String, Map<String, Any?>>>()

        override suspend fun snapshot(entity: String): Map<String, Map<String, Any?>> = data[entity]?.toMap().orEmpty()

        override suspend fun apply(entity: String, live: Map<String, SyncOp>, tombstones: Map<String, SyncOp>) {
            val table = data.getOrPut(entity) { mutableMapOf() }
            live.forEach { (slot, op) ->
                table[slot] = op.d?.entries?.associate { it.key to it.value.toString().trim('"') }.orEmpty()
            }
            tombstones.forEach { (slot, _) -> table.remove(slot) }
        }

        fun put(entity: String, site: String, gid: Long, payload: Map<String, Any?>) {
            data.getOrPut(entity) { mutableMapOf() }[entity + "|" + gallerySyncKey(site, gid)] = payload
        }

        fun remove(entity: String, site: String, gid: Long) {
            data[entity]?.remove(entity + "|" + gallerySyncKey(site, gid))
        }

        fun has(entity: String, site: String, gid: Long) = data[entity]?.containsKey(entity + "|" + gallerySyncKey(site, gid)) == true
    }
}
