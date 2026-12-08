package com.ehviewer.core.source.picacg

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「模拟直链过期」的假数据开关。
 *
 * 真机上 picacg 的正文页直链带时效令牌，过期后取图 401。假数据原来是本地直接生成 PNG，
 * 这条路径**永远走不到**，于是「401 → 回详情刷新直链 → 重放一次」没法验。
 * 打开 [PicacgFake.expiredToken] 后：
 * - 第一次取 `/pages` 给 `token=stale`（取图回 401）；
 * - 刷新一次（第二次取 `/pages`）给 `token=fresh`（取图 200）。
 */
class PicacgFakeTokenTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun pagesOf(path: String): List<JsonObject> {
        val root = json.parseToJsonElement(PicacgFake.response(path).body.decodeToString()).jsonObject
        return root["data"]!!.jsonObject["pages"]!!.jsonObject["docs"]!!.jsonArray.map { it.jsonObject["media"]!!.jsonObject }
    }

    private fun imageUrlOf(media: JsonObject): String = media["fileServer"]!!.jsonPrimitive.content + "/static/" + media["path"]!!.jsonPrimitive.content

    private val pagesPath = "comics/${PicacgFake.idOf(100)}/order/1/pages?page=1"

    @Test
    fun `关掉开关仍然是本地假图`() {
        PicacgFake.expiredToken = false
        val url = imageUrlOf(pagesOf(pagesPath).first())
        assertTrue("默认应该还是本地假图：$url", PicacgFake.isFakeImage(url))
        assertTrue(!PicacgFake.usesFakeImageHost(url))
    }

    @Test
    fun `第一次给旧令牌，刷新一次给新令牌`() {
        PicacgFake.expiredToken = true // setter 会把计数清零
        val first = imageUrlOf(pagesOf(pagesPath).first())
        assertTrue("第一次应是旧令牌：$first", first.contains("token=stale"))
        assertTrue(PicacgFake.usesFakeImageHost(first))
        assertEquals("旧令牌取图回 401", 401, PicacgFake.imageStatus(first))

        // 阅读器收到 401 后回详情刷新（第二次 /pages）
        val refreshed = imageUrlOf(pagesOf(pagesPath).first())
        assertTrue("刷新后应是新令牌：$refreshed", refreshed.contains("token=fresh"))
        assertEquals("新令牌取图 200", 200, PicacgFake.imageStatus(refreshed))
        PicacgFake.expiredToken = false
    }

    @Test
    fun `每页都有完整地址`() {
        PicacgFake.expiredToken = true
        val pages = pagesOf(pagesPath)
        assertEquals(12, pages.size)
        pages.forEach { media ->
            val url = imageUrlOf(media)
            // 契约是 `fileServer.trimEnd('/') + "/static/" + path`，这里顺着它走
            assertTrue("地址不完整：$url", url.startsWith("https://${PicacgFake.IMAGE_HOST}/") && url.contains("/static/"))
        }
        PicacgFake.expiredToken = false
    }
}
