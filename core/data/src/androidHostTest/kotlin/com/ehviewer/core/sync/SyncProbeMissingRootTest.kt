package com.ehviewer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/**
 * 「测试连接」里那两个探测，在**根目录还不存在**时的真实行为。
 *
 * 起因：向导第 2 步对 `http://host/qa-root-xyz`（这一级本身不存在）显示
 * 「连接正常，但根目录不可写（检查目录权限）」——用户会跑去改权限，其实问题是
 * 地址里那一级目录没建。
 *
 * 这里钉住两件事实：
 * 1. 根目录不存在时 `list` 抛 `NOT_FOUND`（不是连接失败，首次配置本来就这样）；
 * 2. `ensureCollection` **只从相对路径的第一段开始建**，`baseUrl` 自己的路径部分
 *    （`qa-root-xyz`）不会补。那一级不存在 → MKCOL 409「父目录不存在」→ 判成不可写。
 *
 * 第 2 条是 `SyncTestConnection` 文案为什么必须区分「根目录不存在但能建」与
 * 「地址里那一级就不存在」的依据。服务不在时整类跳过。
 */
class SyncProbeMissingRootTest {
    private val baseUrl = (System.getenv("WEBDAV_TEST_URL") ?: "http://127.0.0.1:18096").trimEnd('/')

    /** 自己带一份，别依赖另一个测试类的内部实现 */
    private class JsonHttpTransport : DavTransport {
        private val http = java.net.http.HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(5))
            .build()

        override suspend fun execute(request: DavRequest): DavResponse = withContext(Dispatchers.IO) {
            val publisher = request.body?.let { java.net.http.HttpRequest.BodyPublishers.ofByteArray(it) }
                ?: java.net.http.HttpRequest.BodyPublishers.noBody()
            val builder = java.net.http.HttpRequest.newBuilder(java.net.URI.create(request.url))
                .method(request.method, publisher)
            request.headers.forEach { (key, value) ->
                if (key.lowercase() !in setOf("content-length", "host", "connection")) builder.header(key, value)
            }
            val response = http.send(builder.build(), java.net.http.HttpResponse.BodyHandlers.ofByteArray())
            DavResponse(
                status = response.statusCode(),
                headers = response.headers().map().mapValues { (_, v) -> v.joinToString(", ") },
                body = response.body(),
            )
        }
    }

    private fun client(url: String) = WebDavClient(
        baseUrl = url,
        transport = JsonHttpTransport(),
        sleeper = {},
        maxAttempts = 1,
        baseDelayMs = 1,
    )

    private fun alive(): Boolean = runCatching {
        java.net.http.HttpClient.newHttpClient().send(
            java.net.http.HttpRequest.newBuilder(java.net.URI.create("$baseUrl/__health")).GET().build(),
            java.net.http.HttpResponse.BodyHandlers.ofString(),
        ).statusCode() == 200
    }.getOrDefault(false)

    @Test
    fun missingRootListThrowsNotFound() = runTest {
        if (!alive()) return@runTest
        val url = "$baseUrl/missing-root-${System.nanoTime()}"
        val e = runCatching { client(url).list("ehviewer-pro", depth = 0) }.exceptionOrNull()
        val dav = e as? DavException ?: error("应为 DavException，实际 $e")
        assertEquals(DavException.Kind.NOT_FOUND, dav.kind)
    }

    @Test
    fun missingBaseLevelMkcolReturns409() = runTest {
        if (!alive()) return@runTest
        // baseUrl 的路径部分（这一级目录）不存在，root 是它下面的 ehviewer-pro
        val url = "$baseUrl/no-such-level-${System.nanoTime()}"
        val e = runCatching {
            client(url).ensureCollection("ehviewer-pro/.write-probe")
        }.exceptionOrNull()
        val dav = e as? DavException ?: error("应为 DavException(409)，实际 $e")
        assertEquals(DavException.Kind.CONFLICT, dav.kind)
        assertEquals(409, dav.status)
        // 报错里带具体是哪一级——文案要能把它透出来
        assertTrue(dav.message.orEmpty().contains("父目录不存在"), "实际文案：${dav.message}")
    }

    @Test
    fun existingBaseLevelCanCreateRoot() = runTest {
        if (!alive()) return@runTest
        // 先把 baseUrl 那一级建出来，模拟「地址存在、只有 ehviewer-pro 还没建」
        val level = "exists-level-${System.nanoTime()}"
        val url = "$baseUrl/$level"
        client(baseUrl).ensureCollection(level)
        runCatching {
            client(url).ensureCollection("ehviewer-pro/.write-probe")
            client(url).delete("ehviewer-pro/.write-probe")
        }.onFailure { error("父目录存在时应该建得出来，实际失败：$it") }
    }
}
