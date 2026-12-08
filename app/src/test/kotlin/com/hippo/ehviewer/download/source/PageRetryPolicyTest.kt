package com.hippo.ehviewer.download.source

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载队列里的「直链过期」处置。
 *
 * 阅读器那条链路上轮已经做了 401→刷新→重放，但**下载**还是整本重试：
 * 一本 24 页要下几分钟，令牌几乎必然过期，整本重拉页表的代价太大，而且拉回来马上又过期。
 * 这里钉住三件事：过期换直链只重试一次；刷新失败只算这一页失败；连续多页失败才整本重拉。
 */
class PageRetryPolicyTest {

    private val expired401 = DownloadHttpException(401, "https://img.example/p1.jpg")
    private val expired403 = DownloadHttpException(403, "https://img.example/p1.jpg")
    private val serverError = DownloadHttpException(500, "https://img.example/p1.jpg")
    private val isExpired: (Throwable) -> Boolean = { it is DownloadHttpException && it.status in setOf(401, 403) }

    @Test
    fun `单页 401 刷新后重试成功`() = runBlocking {
        var refreshed = 0
        var retried = 0

        val ok = retryExpiredPage(
            failure = expired401,
            alreadyRefreshed = false,
            isExpired = isExpired,
            refresh = {
                refreshed++
                true
            },
            retry = {
                retried++
                null // 用新直链成功
            },
        )

        assertTrue(ok)
        assertEquals(1, refreshed)
        assertEquals(1, retried)
    }

    @Test
    fun `403 同样算过期`() = runBlocking {
        val ok = retryExpiredPage(expired403, false, isExpired, { true }, { null })
        assertTrue(ok)
    }

    @Test
    fun `刷新失败则该页失败但不中止整本`() = runBlocking {
        var retried = 0
        val ok = retryExpiredPage(
            failure = expired401,
            alreadyRefreshed = false,
            isExpired = isExpired,
            refresh = { false }, // 详情也拿不到
            retry = {
                retried++
                null
            },
        )

        assertFalse(ok)
        assertEquals("刷新失败就不该再撞一次", 0, retried)
    }

    @Test
    fun `同一话只刷新一次`() = runBlocking {
        var refreshed = 0
        val ok = retryExpiredPage(
            failure = expired401,
            alreadyRefreshed = true, // 这一话已经刷过了
            isExpired = isExpired,
            refresh = {
                refreshed++
                true
            },
            retry = { null },
        )

        assertFalse(ok)
        assertEquals("同一话不重复打详情", 0, refreshed)
    }

    @Test
    fun `500 不刷新`() = runBlocking {
        var refreshed = 0
        val ok = retryExpiredPage(serverError, false, isExpired, {
            refreshed++
            true
        }, { null })
        assertFalse(ok)
        assertEquals(0, refreshed)
    }

    @Test
    fun `网络异常不刷新`() = runBlocking {
        var refreshed = 0
        val ok = retryExpiredPage(IOException("timeout"), false, isExpired, {
            refreshed++
            true
        }, { null })
        assertFalse(ok)
        assertEquals(0, refreshed)
    }

    @Test
    fun `刷新成功但重试仍失败`() = runBlocking {
        val ok = retryExpiredPage(expired401, false, isExpired, { true }, { expired401 })
        assertFalse(ok)
    }

    @Test
    fun `一两页失败不整本重拉`() {
        assertFalse(shouldRefetchPlan(failedPages = 0, attemptedPages = 12))
        assertFalse(shouldRefetchPlan(failedPages = 1, attemptedPages = 12))
        assertFalse(shouldRefetchPlan(failedPages = 2, attemptedPages = 12))
    }

    @Test
    fun `连续多页失败才整本重拉`() {
        assertTrue(shouldRefetchPlan(failedPages = 3, attemptedPages = 12))
        assertTrue(shouldRefetchPlan(failedPages = 8, attemptedPages = 12))
    }

    @Test
    fun `一轮全挂也算整本重拉`() {
        // 只剩 1-2 页可下时全失败，等价于「连续多页」
        assertTrue(shouldRefetchPlan(failedPages = 1, attemptedPages = 1))
        assertTrue(shouldRefetchPlan(failedPages = 2, attemptedPages = 2))
    }
}
