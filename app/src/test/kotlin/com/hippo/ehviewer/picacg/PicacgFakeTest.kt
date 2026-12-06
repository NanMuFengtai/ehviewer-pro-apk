package com.hippo.ehviewer.picacg

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内测假响应的形状。
 *
 * 假数据要是 JSON 拼错，界面上只会显示「解析失败」，很难看出是夹具的问题——
 * 所以这里把每个端点拼出来的 JSON 都过一遍解析（不联网，也不需要 Android 运行时）。
 */
class PicacgFakeTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun body(path: String): String = PicacgFake.response(path).body.decodeToString()

    @Test
    fun listPageHasComics() {
        val root = json.parseToJsonElement(body("comics?page=1&s=dd")).jsonObject
        val comics = root["data"]!!.jsonObject["comics"]!!.jsonObject
        val docs = comics["docs"]!!.jsonArray
        assertEquals(6, docs.size)
        val first = docs[0].jsonObject
        assertTrue(first["_id"]!!.jsonPrimitive.content.startsWith("fake-"))
        assertTrue(first.containsKey("thumb"))
        assertTrue(first.containsKey("pagesCount"))
        // 列表要能分页，不然 UI 的 hasMore 永远 false
        assertEquals(3, comics["pages"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun detailHasComic() {
        val root = json.parseToJsonElement(body("comics/fake-2-1")).jsonObject
        val comic = root["data"]!!.jsonObject["comic"]!!.jsonObject
        assertEquals("fake-2-1", comic["_id"]!!.jsonPrimitive.content)
        assertTrue(comic["title"]!!.jsonPrimitive.content.isNotBlank())
    }

    // 接口给的是「新 → 旧」，core 会翻成阅读顺序；这里只保证两话都在
    @Test
    fun epsHasTwoChapters() {
        val root = json.parseToJsonElement(body("comics/fake-1/eps?page=1")).jsonObject
        val docs = root["data"]!!.jsonObject["eps"]!!.jsonObject["docs"]!!.jsonArray
        assertEquals(2, docs.size)
    }

    @Test
    fun pagesHasTwelveImages() {
        val root = json.parseToJsonElement(body("comics/fake-1/order/2/pages?page=1")).jsonObject
        val docs = root["data"]!!.jsonObject["pages"]!!.jsonObject["docs"]!!.jsonArray
        assertEquals(12, docs.size)
        val media = docs[0].jsonObject["media"]!!.jsonObject
        val path = media["path"]!!.jsonPrimitive.content
        // order 要体现在图片路径上，切话时才能看出换了一话
        assertTrue(path.startsWith("p2-"))
    }

    @Test
    fun categoriesAreListed() {
        val root = json.parseToJsonElement(body("categories")).jsonObject
        val docs = root["data"]!!.jsonObject["categories"]!!.jsonArray
        assertEquals(3, docs.size)
    }

    // 相关推荐/排行榜的 data.comics 是数组，不是分页对象；拼错会静默变成空
    @Test
    fun recommendationIsAListNotAPageObject() {
        val root = json.parseToJsonElement(body("comics/fake-1-0/recommendation")).jsonObject
        val comics = root["data"]!!.jsonObject["comics"]!!.jsonArray
        assertEquals(4, comics.size)
        assertTrue(comics[0].jsonObject["_id"]!!.jsonPrimitive.content.startsWith("fake-"))
    }

    // 相关推荐点进去也要能打开：id 是 fake-recommend-N，不能只认纯数字
    @Test
    fun relatedIdsLeadToARealDetail() {
        val root = json.parseToJsonElement(body("comics/fake-recommend-2")).jsonObject
        val comic = root["data"]!!.jsonObject["comic"]!!.jsonObject
        assertEquals("fake-recommend-2", comic["_id"]!!.jsonPrimitive.content)
        assertTrue(comic["pagesCount"]!!.jsonPrimitive.content.toInt() > 0)
    }

    @Test
    fun unknownPathStillGivesEnvelope() {
        val root = json.parseToJsonElement(body("whatever")).jsonObject
        assertEquals(200, root["code"]!!.jsonPrimitive.content.toInt())
    }
}
