package com.ehviewer.core.source.eh

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * 假传输层：把每次 POST 的 URL / 头 / 表单体都记下来，
 * 并按队列返回预设状态码与正文。
 */
private class Recorder(
    private val replies: MutableList<Pair<Int, String>> = mutableListOf(),
) : SourceHttp {
    data class Call(val url: String, val headers: Map<String, String>, val body: String)

    val calls = mutableListOf<Call>()

    private fun next(): Pair<Int, String> = if (replies.isEmpty()) 200 to "<html>ok</html>" else replies.removeAt(0)

    override suspend fun get(url: String, headers: Map<String, String>, range: LongRange?): SourceResponse {
        calls += Call(url, headers, "")
        val (status, body) = next()
        return SourceResponse(status, body.encodeToByteArray())
    }

    override suspend fun post(url: String, headers: Map<String, String>, body: ByteArray): SourceResponse {
        calls += Call(url, headers, body.decodeToString())
        val (status, text) = next()
        return SourceResponse(status, text.encodeToByteArray())
    }
}

class EhFavoritesApiTest {

    private val origin = "https://e-hentai.org"
    private val galleryId = 4382956L
    private val token = "1a2b3c4d5e"

    private fun api(recorder: Recorder, interval: Long = 0, sleeps: MutableList<Long>? = null) = EhFavoritesApi(
        http = recorder,
        origin = origin,
        intervalMillis = interval,
        sleep = { sleeps?.add(it) },
    )

    @Test
    fun addToSpecificCategoryUsesFavcat() = runBlocking {
        val recorder = Recorder()
        api(recorder).modifyFavorites(galleryId, token, dstCat = 3)

        val call = recorder.calls.single()
        assertEquals(
            "https://e-hentai.org/gallerypopups.php?gid=4382956&t=1a2b3c4d5e&act=addfav",
            call.url,
        )
        assertEquals("favcat=3&favnote=&apply=Apply+Changes&update=1", call.body)
        assertEquals("application/x-www-form-urlencoded", call.headers["content-type"])
    }

    @Test
    fun removeUsesDeletefavAction() = runBlocking {
        val recorder = Recorder()
        api(recorder).modifyFavorites(galleryId, token, dstCat = -1)

        val call = recorder.calls.single()
        assertTrue(call.url.endsWith("act=deletefav"), call.url)
        // 移出时不能再带 favcat，否则服务端会当成「移到某个夹」
        assertTrue(!call.body.contains("favcat"), call.body)
    }

    @Test
    fun noteIsFormEncoded() = runBlocking {
        val recorder = Recorder()
        api(recorder).modifyFavorites(galleryId, token, dstCat = 0, note = "a b&c=中")

        val body = recorder.calls.single().body
        // 空格是 +，& 和 = 必须转义，否则会把表单切坏
        assertTrue(body.startsWith("favcat=0&favnote=a+b%26c%3D"), body)
    }

    @Test
    fun batchRemoveUsesDdactDelete() = runBlocking {
        val recorder = Recorder()
        api(recorder).modifyFavorites(listOf(11L, 22L), srcCat = 2, dstCat = -1)

        val call = recorder.calls.single()
        assertEquals("https://e-hentai.org/favorites.php?favcat=2", call.url)
        assertEquals(
            "ddact=delete&modifygids%5B%5D=11&modifygids%5B%5D=22",
            call.body,
        )
    }

    @Test
    fun batchMoveUsesDdactFavN() = runBlocking {
        val recorder = Recorder()
        api(recorder).modifyFavorites(listOf(7L), srcCat = 0, dstCat = 5)

        val call = recorder.calls.single()
        assertEquals("ddact=fav5&modifygids%5B%5D=7", call.body)
    }

    @Test
    fun emptyBatchSendsNothing() = runBlocking {
        val recorder = Recorder()
        val result = api(recorder).modifyFavorites(emptyList(), srcCat = 0, dstCat = 0)
        assertEquals(0, result.movedCount)
        assertTrue(recorder.calls.isEmpty())
    }

    @Test
    fun httpErrorBecomesSourceException(): Unit = runBlocking {
        val recorder = Recorder(mutableListOf(403 to "forbidden"))
        assertFailsWith<SourceException.Http> {
            api(recorder).modifyFavorites(galleryId, token, dstCat = 0)
        }
    }

    @Test
    fun signedOutBodyBecomesUnauthorized(): Unit = runBlocking {
        // 站点未登录时也回 200，只能靠正文认
        val recorder = Recorder(mutableListOf(200 to "<p>You are not signed in.</p>"))
        assertFailsWith<SourceException.Unauthorized> {
            api(recorder).modifyFavorites(galleryId, token, dstCat = 0)
        }
    }

    @Test
    fun batchAddWaitsOneSecondBetweenItems() = runBlocking {
        val recorder = Recorder()
        val sleeps = mutableListOf<Long>()
        val result = api(recorder, interval = 1000, sleeps = sleeps).addFavorites(
            listOf(1L to "a", 2L to "b", 3L to "c"),
            dstCat = 4,
        )
        assertEquals(3, result.movedCount)
        // 第一本前面不等，之后每本之间等一次
        assertEquals(listOf(1000L, 1000L), sleeps)
        assertEquals(3, recorder.calls.size)
        assertTrue(recorder.calls.all { it.body.startsWith("favcat=4&") })
    }

    @Test
    fun batchAddStopsOnFailure(): Unit = runBlocking {
        val recorder = Recorder(mutableListOf(200 to "ok", 403 to "blocked"))
        // 中途失败直接抛给调用方（不吞异常），已经加进去的那几本不回滚
        assertFailsWith<SourceException.Http> {
            api(recorder).addFavorites(listOf(1L to "a", 2L to "b", 3L to "c"), dstCat = 1)
        }
        // 失败后不能继续打后面那本
        assertEquals(2, recorder.calls.size)
    }

    @Test
    fun invalidCategoryIsRejectedBeforeRequest() = runBlocking {
        val recorder = Recorder()
        assertFailsWith<IllegalArgumentException> {
            api(recorder).modifyFavorites(galleryId, token, dstCat = 12)
        }
        assertTrue(recorder.calls.isEmpty())
    }

    @Test
    fun selectedCategoryIsParsedFromPopupPage() = runBlocking {
        val html = """
            <select name="favcat">
              <option value="0">默认</option>
              <option value="1">夹 1</option>
              <option value="3" selected="selected">夹 3</option>
            </select>
        """.trimIndent()
        assertEquals(3, EhFavParser.selectedCategory(html))
        // 属性顺序反过来也要认
        assertEquals(5, EhFavParser.selectedCategory("""<option selected="selected" value="5">x</option>"""))
        // 没收藏时没有任何 selected
        assertEquals(null, EhFavParser.selectedCategory("""<option value="0">默认</option>"""))
        // 两位数不是合法夹
        assertEquals(null, EhFavParser.selectedCategory("""<option value="12" selected="selected">x</option>"""))
    }

    @Test
    fun favoriteSlotReadsPopupPage(): Unit = runBlocking {
        val recorder = Recorder(
            mutableListOf(
                200 to """<select name="favcat"><option value="7" selected="selected">x</option></select>""",
            ),
        )
        assertEquals(7, api(recorder).favoriteSlot(galleryId, token))
        assertEquals(
            "https://e-hentai.org/gallerypopups.php?gid=4382956&t=1a2b3c4d5e&act=addfav",
            recorder.calls.single().url,
        )
    }

    @Test
    fun wireEncodingRoundTripsUnicode() = runBlocking {
        // 中文按 UTF-8 逐字节转义，逗号/斜杠这些也要转
        assertEquals("a+b", EhFavWire.encode("a b"))
        assertEquals("%E4%B8%AD", EhFavWire.encode("中"))
        assertEquals("a%2Fb%2Cc", EhFavWire.encode("a/b,c"))
    }
}
