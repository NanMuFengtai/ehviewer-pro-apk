package com.hippo.ehviewer.picacg

import com.ehviewer.core.source.SourceImage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 正文页取图的失败与过期策略。
 *
 * 真机上必有、假数据以前验不出来的两条：直链令牌过期（401/403）和并发被限流。
 * 判据全是纯函数 + 可注入的取图函数，所以这里不需要网络也不需要设备。
 */
class PicacgImagePolicyTest {

    private fun image(url: String) = SourceImage(urls = listOf(url))

    @Test
    fun `401 换新直链后重放一次成功`() = runBlocking {
        val stale = image("https://img.example/p1.jpg?token=stale")
        val fresh = image("https://img.example/p1.jpg?token=fresh")
        var fetched = 0
        var refreshed = 0
        var slept = 0L

        val result = fetchPageBytesWithTokenRefresh(
            initial = stale,
            refresh = {
                refreshed++
                fresh
            },
            fetch = { img ->
                fetched++
                if (img === stale) throw PicacgImageHttpException(401, img.primaryUrl)
                byteArrayOf(1, 2, 3)
            },
            sleep = { slept += it },
        )

        assertEquals(2, fetched) // 第一次失败 + 重放一次
        assertEquals(1, refreshed) // 只刷新一次
        assertSame(fresh, result.image) // 落盘按新直链算扩展名
        assertEquals(3, result.bytes.size)
        assertEquals(PicacgImagePolicy.retryDelayMs(1), slept) // 重放前退避过
    }

    @Test
    fun `401 两次就失败，不再刷新第三次`() = runBlocking {
        val stale = image("https://img.example/p1.jpg?token=stale")
        var fetched = 0
        var refreshed = 0

        try {
            fetchPageBytesWithTokenRefresh(
                initial = stale,
                refresh = {
                    refreshed++
                    image("https://img.example/p1.jpg?token=fresh")
                },
                fetch = {
                    fetched++
                    throw PicacgImageHttpException(401, it.primaryUrl)
                },
                sleep = {},
            )
            fail("第二次还是 401，应该往上抛")
        } catch (e: PicacgImageHttpException) {
            assertEquals(401, e.status)
        }
        assertEquals(2, fetched) // 只重放一次，不无限重试
        assertEquals(1, refreshed)
    }

    @Test
    fun `403 也算令牌过期`() = runBlocking {
        val result = fetchPageBytesWithTokenRefresh(
            initial = image("https://img.example/p2.jpg"),
            refresh = { image("https://img.example/p2.jpg?token=fresh") },
            fetch = { img ->
                if (img.primaryUrl.contains("token=")) byteArrayOf(9) else throw PicacgImageHttpException(403, img.primaryUrl)
            },
            sleep = {},
        )
        assertEquals(1, result.bytes.size)
    }

    @Test
    fun `500 不换直链重放`() = runBlocking {
        var refreshed = 0
        try {
            fetchPageBytesWithTokenRefresh(
                initial = image("https://img.example/p3.jpg"),
                refresh = {
                    refreshed++
                    image("https://img.example/p3.jpg?v=2")
                },
                fetch = { throw PicacgImageHttpException(500, it.primaryUrl) },
                sleep = {},
            )
            fail("500 应该直接上抛")
        } catch (e: PicacgImageHttpException) {
            assertEquals(500, e.status)
        }
        assertEquals(0, refreshed) // 换 URL 也没用，别浪费一次详情请求
    }

    @Test
    fun `刷新拿不到新直链就保留原错误`() = runBlocking {
        var fetched = 0
        try {
            fetchPageBytesWithTokenRefresh(
                initial = image("https://img.example/p4.jpg"),
                refresh = { null },
                fetch = {
                    fetched++
                    throw PicacgImageHttpException(401, it.primaryUrl)
                },
                sleep = {},
            )
            fail("刷新失败应该上抛原错误")
        } catch (e: PicacgImageHttpException) {
            assertEquals(401, e.status)
        }
        assertEquals(1, fetched)
    }

    @Test
    fun `重试退避逐次翻倍且有上限`() {
        assertEquals(300L, PicacgImagePolicy.retryDelayMs(1))
        assertEquals(600L, PicacgImagePolicy.retryDelayMs(2))
        assertEquals(1200L, PicacgImagePolicy.retryDelayMs(3))
        assertEquals(2400L, PicacgImagePolicy.retryDelayMs(4))
        // 越界的轮次不再翻倍（别等几分钟）
        assertEquals(2400L, PicacgImagePolicy.retryDelayMs(9))
        assertEquals(300L, PicacgImagePolicy.retryDelayMs(0))
    }

    @Test
    fun `连续失败三次就停`() {
        assertTrue(!PicacgImagePolicy.shouldGiveUp(0))
        assertTrue(!PicacgImagePolicy.shouldGiveUp(2))
        assertTrue(PicacgImagePolicy.shouldGiveUp(3))
        assertTrue(PicacgImagePolicy.shouldGiveUp(4))
    }

    @Test
    fun `同一话并发上限 3，小于队列上限`() {
        assertEquals(3, PicacgImagePolicy.MAX_CONCURRENT_FETCHES)
        assertTrue(PicacgImagePolicy.MAX_CONCURRENT_FETCHES < PicacgImagePolicy.MAX_QUEUED_REQUESTS)
    }

    @Test
    fun `状态码分类`() {
        assertTrue(PicacgImagePolicy.isTokenExpired(401))
        assertTrue(PicacgImagePolicy.isTokenExpired(403))
        assertTrue(!PicacgImagePolicy.isTokenExpired(404))
        assertTrue(!PicacgImagePolicy.isTokenExpired(500))
        assertNull(null as String?) // 占位：这组判据只关心布尔
    }
}
