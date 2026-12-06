package com.ehviewer.core.source.hitomi

import com.ehviewer.core.source.QueryMode
import com.ehviewer.core.source.SourceCapability
import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceQuery
import com.ehviewer.core.source.SourceResponse
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** 记录调用次数、按 URL 返回假响应的 SourceHttp。 */
private class FakeHttp(
    private val handler: suspend (url: String, headers: Map<String, String>, range: LongRange?) -> SourceResponse,
) : SourceHttp {
    var calls = 0
        private set
    val urls = mutableListOf<String>()

    override suspend fun get(url: String, headers: Map<String, String>, range: LongRange?): SourceResponse {
        calls++
        urls.add(url)
        return handler(url, headers, range)
    }
}

private const val DOMAIN = "gold-usergeneratedcontent.net"
private const val HOME_HTML = "<script src=\"//ltn.gold-usergeneratedcontent.net/common.js\"></script>"
private const val GALLERY_HASH = "34c5e1a0494c50641c8755b80a36ebccb668de45202f9f65cd3e98cb867e6fa7"

private fun response(
    status: Int,
    body: ByteArray = ByteArray(0),
    headers: Map<String, String> = emptyMap(),
) = SourceResponse(status, body, headers)

class HitomiSourceTest {

    // 1. 18 页的 gallery.js：标题、艺术家为空、标签命名空间、related、日期
    @Test
    fun parsesGalleryFixture() {
        val gallery = HitomiJson.parseGallery(fixtureText("gallery_4380650.js"))
        assertEquals(4380650L, gallery.id)
        assertEquals(18, gallery.files.size)
        assertTrue(gallery.artists.isEmpty())
        assertEquals(5, gallery.related.size)
        assertEquals(setOf("tag" to "rough translation"), gallery.tags.map { it.namespace to it.name }.toSet())
        assertEquals("english", gallery.language)
        assertEquals("doujinshi", gallery.kind)
        assertEquals(false, gallery.hasVideo)
        val date = assertNotNull(gallery.publishedAt)
        assertEquals("2026-12-05T08:13:00Z", date.toString())
    }

    // 2. 1000+ 页的 imageset：页数按 files 数量走，不截断
    @Test
    fun parsesImagesetWithThousandPages() {
        val gallery = HitomiJson.parseGallery(fixtureText("gallery_4380635.js"))
        assertEquals(4380635L, gallery.id)
        assertEquals(1315, gallery.files.size)
        assertEquals("imageset", gallery.kind)
        assertEquals(73, gallery.tags.size)
        assertTrue(gallery.files.first().width > 0)
    }

    // 3. gg.js：o、b、case 列表与 w1/w2、目录顺序
    @Test
    fun buildsImageUrlsFromGg() {
        val gg = HitomiImages.parseGg(fixtureText("gg.js"))
        assertEquals(1, gg.initial)
        assertEquals("1796457601", gg.base)
        assertTrue(2042 in gg.numbers, "fa7 的 g=2042 应该在 case 列表里")

        assertEquals(
            "https://w1.$DOMAIN/1796457601/2042/$GALLERY_HASH.webp",
            HitomiImages.pageUrl(DOMAIN, gg, GALLERY_HASH),
        )
        assertEquals(
            "https://tn.$DOMAIN/webpbigtn/7/fa/$GALLERY_HASH.webp",
            HitomiImages.thumbUrl(DOMAIN, GALLERY_HASH),
        )

        // 不在 case 列表里的 g 走 w2；末三位反过来拼回去才是索引里的键
        val unusedG = (0..4095).first { it !in gg.numbers }
        val hex = unusedG.toString(16).padStart(3, '0')
        val other = "a".repeat(61) + hex[1] + hex[2] + hex[0]
        assertTrue(HitomiImages.pageUrl(DOMAIN, gg, other).startsWith("https://w2."))

        assertFailsWith<SourceException.Parse> {
            HitomiImages.pageUrl(DOMAIN, gg, "not-a-hash")
        }
    }

    // 4. nozomi：25 个 id + Content-Range 总量 + hasMore
    @Test
    fun readsNozomiPage() = runHitomiTest {
        val http = FakeHttp { url, _, range ->
            assertTrue(url.endsWith("/n/index-all.nozomi"), url)
            assertEquals(0L, range?.first)
            assertEquals(99L, range?.last)
            response(
                status = 206,
                body = fixture("nozomi_25.bin"),
                headers = mapOf("content-range" to "bytes 0-99/5013216"),
            )
        }
        val page = HitomiApi(http, sleep = {}).nozomiPage("https://ltn.$DOMAIN/n/index-all.nozomi", 0, 25)
        assertEquals(25, page.ids.size)
        assertEquals(4380650L, page.ids.first())
        assertTrue(page.hasMore)

        // 第二页：起点必须按 4 字节对齐
        var start = -1L
        val http2 = FakeHttp { _, _, range ->
            start = range!!.first
            response(206, ByteArray(100), mapOf("content-range" to "bytes 100-199/5013216"))
        }
        HitomiApi(http2, sleep = {}).nozomiPage("https://ltn.$DOMAIN/n/index-all.nozomi", 1, 25)
        assertEquals(100L, start)
    }

    // 5. b-tree：节点解码 + 命中 + 未命中
    @Test
    fun searchesBtreeWithFixtures() = runHitomiTest {
        val meta = Json.parseToJsonElement(fixtureText("btree/bigbreasts_meta.json")).jsonObject
        val version = meta.getValue("version").jsonPrimitive.content
        val nodes = meta.getValue("nodes").jsonArray.associate { node ->
            node.jsonObject.getValue("addr").jsonPrimitive.long to
                node.jsonObject.getValue("file").jsonPrimitive.content
        }
        val dataFile = meta.getValue("dataFile").jsonPrimitive.content
        val dataOffset = meta.getValue("dataOffset").jsonPrimitive.long
        val expected = meta.getValue("ids").jsonArray.map { it.jsonPrimitive.long }

        assertEquals(meta.getValue("keyHex").jsonPrimitive.content, HitomiIndex.sha256Key("big breasts").toHex())

        val node0 = HitomiIndex.parseNode(fixture("btree/bigbreasts_node_0.bin"))
        assertEquals(15, node0.keys.size)
        assertEquals(15, node0.dataRanges.size)
        assertTrue(!node0.isLeaf())

        val http = FakeHttp { url, _, range ->
            val start = range!!.first
            if (url.endsWith(".index")) {
                val file = nodes[start] ?: error("夹具里没有地址 $start 的节点：$url")
                response(206, fixture("btree/$file"), mapOf("content-range" to "bytes $start-${range.last}/2034866976"))
            } else {
                assertEquals(dataOffset, start)
                response(
                    206,
                    fixture("btree/$dataFile"),
                    mapOf("content-range" to "bytes $start-${range.last}/2682109952"),
                )
            }
        }
        val index = HitomiIndex(HitomiApi(http, sleep = {}))
        assertEquals(expected, index.lookup("big breasts", DOMAIN, version))

        // 未命中：同一棵树里不存在的 key
        val missMeta = Json.parseToJsonElement(fixtureText("btree/missterm_meta.json")).jsonObject
        val missVersion = missMeta.getValue("version").jsonPrimitive.content
        val missNodes = missMeta.getValue("nodes").jsonArray.associate { node ->
            node.jsonObject.getValue("addr").jsonPrimitive.long to
                node.jsonObject.getValue("file").jsonPrimitive.content
        }
        val missHttp = FakeHttp { url, _, range ->
            val start = range!!.first
            val file = missNodes[start] ?: error("夹具里没有地址 $start 的节点：$url")
            response(206, fixture("btree/$file"), mapOf("content-range" to "bytes $start-${range.last}/2034866976"))
        }
        assertTrue(HitomiIndex(HitomiApi(missHttp, sleep = {})).lookup("zzzznotexistqqq", DOMAIN, missVersion).isEmpty())
    }

    // 6. 错误映射：404 → NotFound、403 → Http、坏 JSON → Parse
    @Test
    fun mapsErrors() = runHitomiTest {
        val notFound = HitomiApi(FakeHttp { _, _, _ -> response(404) }, sleep = {})
        assertFailsWith<SourceException.NotFound> {
            notFound.request("https://ltn.$DOMAIN/galleries/1.js", emptyMap())
        }

        val forbidden = HitomiApi(FakeHttp { _, _, _ -> response(403) }, sleep = {})
        val error = assertFailsWith<SourceException.Http> {
            forbidden.request("https://ltn.$DOMAIN/galleries/1.js", emptyMap())
        }
        assertEquals(403, error.status)

        assertFailsWith<SourceException.Parse> {
            HitomiJson.parseGallery("var galleryinfo = {oops")
        }
    }

    // 7. 网络异常重试：前两次抛 IOException，第三次成功
    @Test
    fun retriesNetworkFailures() = runHitomiTest {
        var failures = 2
        val http = FakeHttp { _, _, _ ->
            if (failures > 0) {
                failures--
                throw IOException("boom")
            }
            response(200, "ok".encodeToByteArray())
        }
        val result = HitomiApi(http, sleep = {}).request("https://ltn.$DOMAIN/gg.js", emptyMap())
        assertEquals(200, result.status)
        assertEquals(3, http.calls)
    }

    // 列表端到端：域名发现 → nozomi → gg.js → 25 本水合，封面带 Referer
    @Test
    fun listsLatestWithCovers() = runHitomiTest {
        val galleryBody = fixture("gallery_4380650.js")
        val http = FakeHttp { url, _, range ->
            when {
                url == "https://hitomi.la/" -> response(200, HOME_HTML.encodeToByteArray())
                url.endsWith("/n/index-all.nozomi") -> response(
                    206,
                    fixture("nozomi_25.bin"),
                    mapOf("content-range" to "bytes ${range!!.first}-${range.last}/5013216"),
                )
                url.endsWith("/gg.js") -> response(200, fixture("gg.js"))
                url.contains("/galleries/") -> response(200, galleryBody)
                else -> error("unexpected url: $url")
            }
        }
        val source = HitomiSource(http)
        val page = source.list(SourceQuery(QueryMode.LATEST))
        assertEquals(25, page.galleries.size)
        assertTrue(page.hasMore)
        val card = page.galleries.first()
        assertEquals("hitomi", card.source.key)
        assertEquals(18, card.pageCount)
        assertNotNull(card.cover)
        assertEquals("https://hitomi.la/", card.cover.headers["referer"])

        val detail = source.detail("4380650")
        assertEquals(18, detail.pages.size)
        assertEquals("https://hitomi.la/", detail.pages.first().headers["referer"])
        assertTrue(detail.pages.first().primaryUrl.startsWith("https://w1.$DOMAIN/"))
        assertEquals(5, detail.relatedIds.size)
        // 章节契约是给 picacg/禁漫加的；hitomi 没有「话」，传 chapter 也要被忽略
        assertTrue(detail.chapters.isEmpty())
        assertEquals(18, source.detail("4380650", chapter = "1").pages.size)
    }

    // 搜索框的命名空间语法：`female:sole female` 的空格属于标签，不拆成两个词
    @Test
    fun parsesNamespacedQueryAsSingleTerm() {
        assertEquals(
            HitomiTerms(positive = listOf("female:sole female"), negative = emptyList()),
            HitomiIndex.parseTerms("female:sole female"),
        )
        assertEquals(
            HitomiTerms(positive = listOf("artist:fei"), negative = emptyList()),
            HitomiIndex.parseTerms("artist:fei"),
        )
        assertEquals(
            HitomiTerms(positive = emptyList(), negative = emptyList(), language = "chinese"),
            HitomiIndex.parseTerms("language:chinese"),
        )
        // 多词 + 排除仍然按空格拆
        assertEquals(
            HitomiTerms(positive = listOf("big", "breasts"), negative = listOf("ahegao")),
            HitomiIndex.parseTerms("big breasts -ahegao"),
        )
        // 不是已知语言码：单列出来，别静默当成没有语言过滤
        assertEquals(
            HitomiTerms(positive = emptyList(), negative = emptyList(), invalidLanguage = "chine"),
            HitomiIndex.parseTerms("language:chine"),
        )
    }

    // 手滑的语言码不该拼出 index-chine.nozomi 去撞 404，报「不支持的语言代码」
    @Test
    fun unknownLanguageReportsUnsupported() = runHitomiTest {
        val http = FakeHttp { url, _, _ ->
            when {
                url == "https://hitomi.la/" -> response(200, HOME_HTML.encodeToByteArray())
                else -> error("unexpected url: $url")
            }
        }
        val source = HitomiSource(http)
        val error = assertFailsWith<SourceException.Unsupported> {
            source.list(SourceQuery(mode = QueryMode.SEARCH, text = "language:chine", pageSize = 3))
        }
        assertEquals(SourceCapability.LANGUAGE_FILTER, error.capability)
        assertTrue(error.message.orEmpty().contains("chine"))
        assertEquals(1, http.calls, "只该有一次首页域名发现，不该去请求 index-chine")
    }

    // 语言过滤：nozomi 是降序的，交集前要排序；单一 language: 查询现在走按页 Range
    @Test
    fun languageFilterKeepsAllIds() = runHitomiTest {
        var rangeUsed: LongRange? = null
        val http = FakeHttp { url, _, range ->
            when {
                url == "https://hitomi.la/" -> response(200, HOME_HTML.encodeToByteArray())
                url.contains("/n/index-chinese.nozomi") -> {
                    rangeUsed = range
                    response(200, idBytes(4380650, 4380649, 4380648))
                }
                url.endsWith("/gg.js") -> response(200, fixture("gg.js"))
                url.contains("/galleries/") -> response(200, fixture("gallery_4380650.js"))
                else -> error("unexpected url: $url")
            }
        }
        val source = HitomiSource(http)
        val page = source.list(SourceQuery(mode = QueryMode.SEARCH, text = "language:chinese", pageSize = 3))
        assertEquals(3, page.galleries.size)
        assertEquals(false, page.hasMore)
        // 只读一页（3 个 id = 12 字节），不是整份 800KB
        assertEquals(0L, rangeUsed?.first)
        assertEquals(11L, rangeUsed?.last)
    }

    // 单一命名空间查询按页 Range 读：female:sole female 不再整包下载 1.9MB 的 tag nozomi
    @Test
    fun namespacedSearchReadsOneRangePage() = runHitomiTest {
        var rangeUsed: LongRange? = null
        var urlUsed = ""
        val http = FakeHttp { url, _, range ->
            when {
                url == "https://hitomi.la/" -> response(200, HOME_HTML.encodeToByteArray())
                url.contains("/n/tag/female%3Asole%20female-all.nozomi") -> {
                    rangeUsed = range
                    urlUsed = url
                    response(
                        206,
                        idBytes(4380650, 4380649, 4380648),
                        mapOf("content-range" to "bytes ${range!!.first}-${range.last}/1962916"),
                    )
                }
                url.endsWith("/gg.js") -> response(200, fixture("gg.js"))
                url.contains("/galleries/") -> response(200, fixture("gallery_4380650.js"))
                else -> error("unexpected url: $url")
            }
        }
        val source = HitomiSource(http)
        val page = source.list(SourceQuery(mode = QueryMode.SEARCH, text = "female:sole female", pageSize = 3))
        assertEquals(3, page.galleries.size)
        assertTrue(page.hasMore)
        assertEquals(0L, rangeUsed?.first)
        assertEquals(11L, rangeUsed?.last)
        assertTrue(urlUsed.endsWith("/n/tag/female%3Asole%20female-all.nozomi"))
    }

    // 命名空间词条要打到站点自己的 nozomi 路径，而不是 b-tree
    @Test
    fun routesNamespacedTermsToNozomi() = runHitomiTest {
        val requested = mutableListOf<String>()
        val http = FakeHttp { url, _, _ ->
            requested += url
            when {
                url == "https://hitomi.la/" -> response(200, HOME_HTML.encodeToByteArray())
                url.contains("/n/artist/fei-all.nozomi") -> response(200, idBytes(4380650, 4380649))
                url.contains("/n/tag/female%3Asole%20female-all.nozomi") -> response(200, idBytes(4380648))
                url.contains("/n/index-chinese.nozomi") -> response(200, idBytes(4380647))
                else -> error("unexpected url: $url")
            }
        }
        val index = HitomiIndex(HitomiApi(http, sleep = {}))
        assertEquals(listOf(4380649L, 4380650L), index.idsForTerm("artist:fei", "all"))
        assertEquals(listOf(4380648L), index.idsForTerm("female:sole female", "all"))
        assertEquals(listOf(4380647L), index.idsForTerm("language:chinese", "all"))
        assertTrue(requested.any { it.endsWith("/n/artist/fei-all.nozomi") })
        assertTrue(requested.any { it.endsWith("/n/index-chinese.nozomi") })
    }
}

private fun idBytes(vararg ids: Int): ByteArray = ByteArray(ids.size * 4) { index ->
    val id = ids[index / 4]
    (id shr ((3 - index % 4) * 8)).toByte()
}

private fun ByteArray.toHex(): String = joinToString("") { byte ->
    val value = byte.toInt() and 0xFF
    "0123456789abcdef"[value shr 4].toString() + "0123456789abcdef"[value and 0x0F]
}
