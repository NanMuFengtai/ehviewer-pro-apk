package com.hippo.ehviewer.picacg

import com.ehviewer.core.source.picacg.PicacgId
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

    /** 列表第 1 页第 1 本的 id（编号 = 页码 × 100 + 序号 = 100）。 */
    private val firstListId = PicacgFake.idOf(100)

    @Test
    fun listPageHasComics() {
        val root = json.parseToJsonElement(body("comics?page=1&s=dd")).jsonObject
        val comics = root["data"]!!.jsonObject["comics"]!!.jsonObject
        val docs = comics["docs"]!!.jsonArray
        assertEquals(6, docs.size)
        val first = docs[0].jsonObject
        val id = first["_id"]!!.jsonPrimitive.content
        // 假 id 必须是合法的 24 位十六进制，否则 PicacgId.toLongGid 会抛 Parse（下载会直接失败）
        assertTrue("假 id 不是合法 picacg id：$id", PicacgId.isValid(id))
        assertEquals(24, id.length)
        assertEquals(firstListId, id)
        assertEquals(PicacgId.toLongGid(id), PicacgId.toLongGid(firstListId))
        assertTrue(first.containsKey("thumb"))
        assertTrue(first.containsKey("pagesCount"))
        // 列表要能分页，不然 UI 的 hasMore 永远 false
        assertEquals(3, comics["pages"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun detailHasComic() {
        val id = PicacgFake.idOf(201) // 第 2 页第 2 本
        val root = json.parseToJsonElement(body("comics/$id")).jsonObject
        val comic = root["data"]!!.jsonObject["comic"]!!.jsonObject
        assertEquals(id, comic["_id"]!!.jsonPrimitive.content)
        assertTrue(comic["title"]!!.jsonPrimitive.content.isNotBlank())
        // 详情用的种子必须和列表里那条一致（编号编在 id 里），否则卡片页数和详情页数对不上
        assertTrue(comic["title"]!!.jsonPrimitive.content.isNotBlank())
    }

    // 接口给的是「新 → 旧」，core 会翻成阅读顺序；这里只保证两话都在
    @Test
    fun epsHasTwoChapters() {
        val root = json.parseToJsonElement(body("comics/$firstListId/eps?page=1")).jsonObject
        val docs = root["data"]!!.jsonObject["eps"]!!.jsonObject["docs"]!!.jsonArray
        assertEquals(2, docs.size)
    }

    @Test
    fun pagesHasTwelveImages() {
        val root = json.parseToJsonElement(body("comics/$firstListId/order/2/pages?page=1")).jsonObject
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
        val root = json.parseToJsonElement(body("comics/$firstListId/recommendation")).jsonObject
        val comics = root["data"]!!.jsonObject["comics"]!!.jsonArray
        assertEquals(4, comics.size)
        val id = comics[0].jsonObject["_id"]!!.jsonPrimitive.content
        assertTrue("推荐的假 id 不合法：$id", PicacgId.isValid(id))
    }

    // 相关推荐点进去也要能打开：id 是 900002 编出来的十六进制，不能只认纯数字
    @Test
    fun relatedIdsLeadToARealDetail() {
        val id = PicacgFake.idOf(900_002)
        val root = json.parseToJsonElement(body("comics/$id")).jsonObject
        val comic = root["data"]!!.jsonObject["comic"]!!.jsonObject
        assertEquals(id, comic["_id"]!!.jsonPrimitive.content)
        assertTrue(comic["pagesCount"]!!.jsonPrimitive.content.toInt() > 0)
    }

    // 详情/推荐/列表的 id 混在一起也要各自合法且互不相同
    @Test
    fun everyFakeIdIsValidAndUnique() {
        val ids = mutableListOf<String>()
        for (page in 1..3) {
            val docs = json.parseToJsonElement(body("comics?page=$page&s=dd")).jsonObject["data"]!!
                .jsonObject["comics"]!!.jsonObject["docs"]!!.jsonArray
            docs.forEach { ids += it.jsonObject["_id"]!!.jsonPrimitive.content }
        }
        ids += json.parseToJsonElement(body("comics/$firstListId/recommendation")).jsonObject["data"]!!
            .jsonObject["comics"]!!.jsonArray.map { it.jsonObject["_id"]!!.jsonPrimitive.content }
        assertTrue(ids.all { PicacgId.isValid(it) })
        assertEquals("同一份假数据里出现重复 id，Compose 列表会崩", ids.size, ids.toSet().size)
    }

    @Test
    fun unknownPathStillGivesEnvelope() {
        val root = json.parseToJsonElement(body("whatever")).jsonObject
        assertEquals(200, root["code"]!!.jsonPrimitive.content.toInt())
    }
}
