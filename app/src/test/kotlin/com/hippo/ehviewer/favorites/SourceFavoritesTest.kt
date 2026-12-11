package com.hippo.ehviewer.favorites

import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.picacg.PicacgId
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `SourceFavorites` 四源实现的失败语义。
 *
 * 重点不是「成功时返回 true」，而是**失败不许假装成功**：
 * 没登录要抛「没登录」，请求炸了要抛带原因的异常，开关型的站点（哔咔/禁漫）
 * 不能把「本来就是收藏」的书点成取消。
 */
class SourceFavoritesTest {

    // ---------- EH：站内 = 本地表 ----------

    @Test
    fun ehAddThenRemoveRoundTrips() = runBlocking {
        val store = FakeEhStore()
        val favorites = EhSourceFavorites(store)

        assertFalse(favorites.isFavorite(42L, "tok"))
        assertTrue(favorites.add(42L, "标题", "tok"))
        assertTrue(favorites.isFavorite(42L, "tok"))

        assertTrue(favorites.remove(42L, "tok"))
        assertFalse(favorites.isFavorite(42L, "tok"))
        assertEquals(listOf("put:42:标题:tok", "remove:42:tok"), store.log)
    }

    @Test
    fun ehListUsesFiftyPerPage() = runBlocking {
        val store = FakeEhStore(
            pages = listOf(FavoriteItem(7L, "第七本", "tok-7")),
        )
        val favorites = EhSourceFavorites(store)

        val page2 = favorites.list(2)

        assertEquals(50, store.offset)
        assertEquals(50, store.limit)
        assertEquals(listOf(FavoriteItem(7L, "第七本", "tok-7")), page2)
        // 页码从 1 开始，0 或负数按第 1 页处理，不要算出负 offset
        favorites.list(0)
        assertEquals(0, store.offset)
    }

    // ---------- nhentai：Authorization: User <token> ----------

    @Test
    fun nhentaiAddReturnsServerState() = runBlocking {
        val gateway = FakeNhentaiGateway()
        val favorites = NhentaiSourceFavorites(gateway) { true }

        assertTrue(favorites.add(100L, "t"))
        assertEquals(listOf("set:100:true"), gateway.log)

        gateway.state = true
        assertTrue(favorites.isFavorite(100L))
    }

    @Test
    fun nhentaiRemoveInvertsServerState() = runBlocking {
        val gateway = FakeNhentaiGateway()
        val favorites = NhentaiSourceFavorites(gateway) { true }

        // set(false) 回 false = 站点说「现在没收藏」 → 移出成功
        assertTrue(favorites.remove(100L))
        assertEquals(listOf("set:100:false"), gateway.log)

        gateway.servedState = true
        // 站点回「还是收藏着」 → 移出失败，不能当成功
        assertFalse(favorites.remove(100L))
    }

    @Test
    fun nhentaiNotSignedInThrows() {
        val favorites = NhentaiSourceFavorites(FakeNhentaiGateway()) { false }

        val error = assertThrows(FavoritesNotSignedInException::class.java) {
            runBlocking { favorites.add(1L, "t") }
        }
        assertTrue(error.message!!.contains("还没登录"))
    }

    @Test
    fun nhentaiRequestFailureIsWrappedWithCause() {
        val gateway = FakeNhentaiGateway().apply { failWith = IOException("timeout") }
        val favorites = NhentaiSourceFavorites(gateway) { true }

        val error = assertThrows(FavoritesRequestException::class.java) {
            runBlocking { favorites.isFavorite(1L) }
        }
        assertTrue(error.message!!.contains("timeout"))
        assertEquals("timeout", error.cause?.message)
        assertEquals(SiteKey.NHENTAI, error.source)
    }

    @Test
    fun nhentaiListMapsTitlesAndUsesOneBasedPages() = runBlocking {
        val gateway = FakeNhentaiGateway().apply {
            servedPage = listOf(11L to "English", 12L to "")
        }
        val favorites = NhentaiSourceFavorites(gateway) { true }

        val items = favorites.list(3)

        assertEquals(3, gateway.pageAsked)
        assertEquals(listOf(FavoriteItem(11L, "English"), FavoriteItem(12L, "")), items)
    }

    // ---------- 禁漫：POST /favorite 是开关 ----------

    @Test
    fun jmAddDoesNotToggleWhenAlreadyFavorited() = runBlocking {
        val gateway = FakeJmGateway().apply { state = true }
        val favorites = JmSourceFavorites(gateway) { true }

        assertTrue(favorites.add(9L, "t"))
        assertEquals("已经是收藏时不能再 toggle，否则会把书取消", 0, gateway.toggleCount)
    }

    @Test
    fun jmAddTogglesOnlyWhenNotFavorited() = runBlocking {
        val gateway = FakeJmGateway().apply { state = false }
        val favorites = JmSourceFavorites(gateway) { true }

        assertTrue(favorites.add(9L, "t"))
        assertEquals(1, gateway.toggleCount)
        assertTrue(gateway.state)
    }

    @Test
    fun jmRemoveTogglesOnlyWhenFavorited() = runBlocking {
        val gateway = FakeJmGateway().apply { state = true }
        val favorites = JmSourceFavorites(gateway) { true }

        assertTrue(favorites.remove(9L))
        assertEquals(1, gateway.toggleCount)
        assertFalse(gateway.state)

        // 本来就没收藏：一次请求都别发
        assertTrue(favorites.remove(9L))
        assertEquals(1, gateway.toggleCount)
    }

    @Test
    fun jmNotSignedInThrows() {
        val favorites = JmSourceFavorites(FakeJmGateway()) { false }

        assertThrows(FavoritesNotSignedInException::class.java) {
            runBlocking { favorites.isFavorite(9L) }
        }
    }

    // ---------- 哔咔：必须完整 id，接口是开关 ----------

    @Test
    fun picacgUsesExtraAsFullId() = runBlocking {
        val gateway = FakePicacgGateway()
        val favorites = PicacgSourceFavorites(gateway, { true }, { null })
        val id = PICACG_FAKE_ID

        assertTrue(favorites.add(PicacgId.toLongGid(id), "标题", id))
        assertEquals(listOf("set:$id:true", "state:$id"), gateway.log)
    }

    @Test
    fun picacgFallsBackToGidTextInDb() = runBlocking {
        val gateway = FakePicacgGateway()
        val favorites = PicacgSourceFavorites(gateway, { true }, { PICACG_FAKE_ID })

        favorites.isFavorite(PicacgId.toLongGid(PICACG_FAKE_ID), extra = null)

        assertEquals(listOf("state:$PICACG_FAKE_ID"), gateway.log)
    }

    @Test
    fun picacgWithoutFullIdFailsBeforeAnyRequest() {
        val gateway = FakePicacgGateway()
        val favorites = PicacgSourceFavorites(gateway, { true }, { null })

        val error = assertThrows(FavoritesRequestException::class.java) {
            runBlocking { favorites.add(123L, "标题") }
        }
        assertTrue(error.message!!.contains("完整 id"))
        assertTrue("拿不到 id 就不该发请求", gateway.log.isEmpty())
    }

    @Test
    fun picacgListMapsFullIdBackToLongGid() = runBlocking {
        val gateway = FakePicacgGateway().apply { servedPage = listOf(PICACG_FAKE_ID to "本子") }
        val favorites = PicacgSourceFavorites(gateway, { true }, { null })

        val items = favorites.list(1)

        assertEquals(1, items.size)
        assertEquals(PicacgId.toLongGid(PICACG_FAKE_ID), items[0].galleryId)
        assertEquals(PICACG_FAKE_ID, items[0].extra)
        assertEquals("本子", items[0].title)
    }

    @Test
    fun picacgNotSignedInThrows() {
        val favorites = PicacgSourceFavorites(FakePicacgGateway(), { false }, { PICACG_FAKE_ID })

        assertThrows(FavoritesNotSignedInException::class.java) {
            runBlocking { favorites.isFavorite(PicacgId.toLongGid(PICACG_FAKE_ID)) }
        }
    }

    // ---------- 注册表 ----------

    @Test
    fun registryCoversExactlyTheFourSourcesWithFavorites() {
        listOf(SiteKey.EH, SiteKey.NHENTAI, SiteKey.PICACG, SiteKey.JM).forEach {
            assertNotNull("$it 应该有实现", SourceFavoritesRegistry.of(it))
        }
        // 没有账号体系的源不提供站内收藏
        assertNull(SourceFavoritesRegistry.of(SiteKey.HITOMI))
        assertNull(SourceFavoritesRegistry.of(SiteKey.HTMANGA))
        assertEquals(4, SourceFavoritesRegistry.all().size)
    }

    private companion object {
        /** 一个合法的 24 位十六进制 id（哔咔）。 */
        const val PICACG_FAKE_ID = "5f7a1b2c3d4e5f6a7b8c9d0e"
    }

    // ---------- 假实现 ----------

    private class FakeEhStore(
        var pages: List<FavoriteItem> = emptyList(),
    ) : EhFavoriteStore {
        val favorite = mutableSetOf<Long>()
        val log = mutableListOf<String>()
        var offset = -1
        var limit = -1

        override suspend fun contains(galleryId: Long) = galleryId in favorite

        override suspend fun put(galleryId: Long, title: String, token: String?) {
            favorite += galleryId
            log += "put:$galleryId:$title:${token ?: ""}"
        }

        override suspend fun remove(galleryId: Long, token: String?) {
            favorite -= galleryId
            log += "remove:$galleryId:${token ?: ""}"
        }

        override suspend fun page(offset: Int, limit: Int): List<FavoriteItem> {
            this.offset = offset
            this.limit = limit
            return pages
        }
    }

    private class FakeNhentaiGateway : NhentaiFavoritesGateway {
        val log = mutableListOf<String>()
        var state = false
        var servedState = false
        var servedPage: List<Pair<Long, String>> = emptyList()
        var pageAsked = -1
        var failWith: Throwable? = null

        override suspend fun state(galleryId: Long): Boolean {
            failWith?.let { throw it }
            log += "state:$galleryId"
            return state
        }

        override suspend fun set(galleryId: Long, favorited: Boolean): Boolean {
            failWith?.let { throw it }
            log += "set:$galleryId:$favorited"
            state = favorited
            return if (favorited) state else servedState
        }

        override suspend fun page(page: Int): List<Pair<Long, String>> {
            failWith?.let { throw it }
            pageAsked = page
            return servedPage
        }
    }

    private class FakeJmGateway : JmFavoritesGateway {
        var state = false
        var toggleCount = 0

        override suspend fun state(albumId: Long) = state

        override suspend fun toggle(albumId: Long): Boolean {
            toggleCount++
            state = !state
            return state
        }

        override suspend fun page(page: Int): List<Pair<Long, String>> = emptyList()
    }

    private class FakePicacgGateway : PicacgFavoritesGateway {
        val log = mutableListOf<String>()
        var servedState = false
        var servedPage: List<Pair<String, String>> = emptyList()

        override suspend fun state(fullId: String): Boolean {
            log += "state:$fullId"
            return servedState
        }

        override suspend fun set(fullId: String, favorite: Boolean) {
            log += "set:$fullId:$favorite"
            servedState = favorite
        }

        override suspend fun page(page: Int): List<Pair<String, String>> = servedPage
    }
}
