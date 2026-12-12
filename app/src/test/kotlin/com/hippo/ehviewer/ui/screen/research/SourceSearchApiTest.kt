package com.hippo.ehviewer.ui.screen.research

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全源搜索的后端行为：并发、失败隔离、key 不串味、E 站退避重试。
 *
 * 全部用假 handler，不联网；延时压到几十毫秒，靠「同时在飞的请求数」证明并发，
 * 不靠墙上时间（CI 上时间断言最容易假红）。
 */
class SourceSearchApiTest {

    @Test
    fun searchAllRunsEverySourceConcurrently() = runBlocking {
        val inFlight = AtomicInteger()
        val maxInFlight = AtomicInteger()
        val handlers = ResearchSource.entries.associateWith { source ->
            object : SourceSearchHandler {
                override suspend fun fetch(mapping: MappedQuery, page: Int, nextUrl: String?): SourceSearchPage {
                    val now = inFlight.incrementAndGet()
                    maxInFlight.updateAndGet { current -> maxOf(current, now) }
                    delay(60)
                    inFlight.decrementAndGet()
                    return SourceSearchPage(source, listOf(item(source, "1")), hasMore = false)
                }
            }
        }

        val outcomes = api(handlers).searchAll("猫", ResearchSource.EH)

        assertEquals(ResearchSource.entries.size, outcomes.size)
        assertTrue("至少两家要同时在飞，实际 ${maxInFlight.get()}", maxInFlight.get() >= 2)
        assertTrue(outcomes.all { it.items.size == 1 })
        assertTrue(outcomes.all { it.error == null })
    }

    @Test
    fun oneSourceFailureKeepsOtherResults() = runBlocking {
        val handlers = ResearchSource.entries.associateWith { source -> echoHandler(source) }.toMutableMap()
        handlers[ResearchSource.NHENTAI] = object : SourceSearchHandler {
            override suspend fun fetch(mapping: MappedQuery, page: Int, nextUrl: String?): SourceSearchPage = throw IOException("nhentai 挂了")
        }

        val outcomes = api(handlers).searchAll("猫", ResearchSource.EH)

        val nhentai = outcomes.single { it.source == ResearchSource.NHENTAI }
        assertNull("失败那条不该有结果", nhentai.page)
        assertEquals("nhentai 挂了", nhentai.error)

        val others = outcomes.filter { it.source != ResearchSource.NHENTAI }
        assertEquals(ResearchSource.entries.size - 1, others.size)
        assertTrue("一家挂了不能连累别家", others.all { it.items.size == 1 && it.error == null })
    }

    @Test
    fun allSourcesFailingDoesNotThrow() = runBlocking {
        val handlers = ResearchSource.entries.associateWith { source ->
            object : SourceSearchHandler {
                override suspend fun fetch(mapping: MappedQuery, page: Int, nextUrl: String?): SourceSearchPage = throw IOException("$source 挂了")
            }
        }

        val outcomes = api(handlers).searchAll("猫", ResearchSource.EH)

        assertEquals(ResearchSource.entries.size, outcomes.size)
        assertTrue(outcomes.all { it.error != null && it.page == null })
    }

    @Test
    fun keysAreNamespacedBySource() = runBlocking {
        // 两站同 id：必须能同时出现在一页里，且 key 不同
        val handlers = ResearchSource.entries.associateWith { source -> echoHandler(source, id = "42") }

        val outcomes = api(handlers).searchAll("42", ResearchSource.EH)
        val items = outcomes.flatMap { it.items }

        assertEquals(ResearchSource.entries.size, items.size)
        assertEquals(ResearchSource.entries.size, items.map { it.key }.toSet().size)
        assertTrue(items.any { it.key == "eh:42" })
        assertTrue(items.any { it.key == "nhentai:42" })
    }

    @Test
    fun ehRetriesOnceAfterFailure() = runBlocking {
        val attempts = AtomicInteger()
        val handlers = mapOf(
            ResearchSource.EH to object : SourceSearchHandler {
                override suspend fun fetch(mapping: MappedQuery, page: Int, nextUrl: String?): SourceSearchPage {
                    if (attempts.incrementAndGet() == 1) throw IOException("509")
                    return SourceSearchPage(ResearchSource.EH, listOf(item(ResearchSource.EH, "7")), hasMore = false)
                }
            },
        )

        val page = api(handlers, retryDelayMs = 1).fetchPage(ResearchSource.EH, mapping(), page = 0)

        assertEquals("第一次失败后应该重试一次", 2, attempts.get())
        assertEquals(1, page.items.size)
    }

    @Test
    fun ehFailureAfterRetryPropagates() = runBlocking {
        val attempts = AtomicInteger()
        val handlers = mapOf(
            ResearchSource.EH to object : SourceSearchHandler {
                override suspend fun fetch(mapping: MappedQuery, page: Int, nextUrl: String?): SourceSearchPage {
                    attempts.incrementAndGet()
                    throw IOException("还是 509")
                }
            },
        )

        assertThrows(IOException::class.java) {
            runBlocking { api(handlers, retryDelayMs = 1).fetchPage(ResearchSource.EH, mapping(), page = 0) }
        }
        assertEquals("只重试一次，不要变成重试风暴", 2, attempts.get())
    }

    @Test
    fun outcomeItemsFallBackToEmptyWhenFailed() = runBlocking {
        val handlers = mapOf(
            ResearchSource.HITOMI to object : SourceSearchHandler {
                override suspend fun fetch(mapping: MappedQuery, page: Int, nextUrl: String?): SourceSearchPage = throw IOException("挂了")
            },
        )

        val outcome = api(handlers).searchAll("猫", ResearchSource.EH, listOf(ResearchSource.HITOMI)).single()

        assertNotNull(outcome.error)
        assertTrue(outcome.items.isEmpty())
    }

    private fun api(
        handlers: Map<ResearchSource, SourceSearchHandler>,
        retryDelayMs: Long = 1,
        ehParallelism: Int = 3,
        timeoutMs: Long = 8_000L,
    ) = SourceSearchApi(handlers, ehParallelism = ehParallelism, retryDelayMs = retryDelayMs, timeoutMs = timeoutMs)

    private fun echoHandler(source: ResearchSource, id: String = "1"): SourceSearchHandler = object : SourceSearchHandler {
        override suspend fun fetch(mapping: MappedQuery, page: Int, nextUrl: String?): SourceSearchPage = SourceSearchPage(source, listOf(item(source, id)), hasMore = false)
    }

    private fun item(source: ResearchSource, id: String) = ResearchItem(
        source = source,
        id = id,
        title = "t$id",
        pages = 10,
        language = null,
        payload = Any(),
    )

    private fun mapping(): MappedQuery = MappedQuery(source = ResearchSource.EH, text = "猫")

    // ---------- 超时隔离 ----------

    @Test
    fun slowSourceTimesOutWithoutBlockingOthers() = runBlocking {
        val handlers = ResearchSource.entries.associateWith { source ->
            if (source == ResearchSource.EH) {
                object : SourceSearchHandler {
                    override suspend fun fetch(mapping: MappedQuery, page: Int, nextUrl: String?): SourceSearchPage {
                        delay(500) // 远超下面的 50ms 超时
                        return SourceSearchPage(source, listOf(item(source, "slow")), hasMore = false)
                    }
                }
            } else {
                echoHandler(source)
            }
        }

        val outcomes = api(handlers, timeoutMs = 50).searchAll("猫", ResearchSource.EH)

        val eh = outcomes.single { it.source == ResearchSource.EH }
        assertTrue("E 站应该被判超时", eh.timedOut)
        assertNull("超时那条不该有结果", eh.page)
        assertTrue("超时文案要写清楚", eh.error!!.contains("超时"))

        val others = outcomes.filter { it.source != ResearchSource.EH }
        assertTrue("一个源超时，其它源必须照常出结果", others.all { it.items.size == 1 && it.error == null })
    }

    @Test
    fun normalSourceIsNotMarkedTimedOut() = runBlocking {
        val outcomes = api(ResearchSource.entries.associateWith { echoHandler(it) }, timeoutMs = 2_000)
            .searchAll("猫", ResearchSource.EH)

        assertTrue("没超时的源不该带超时标记", outcomes.none { it.timedOut })
    }

    // ---------- 分页去重（按 site:id，保序） ----------

    @Test
    fun mergePageDropsOverlapBetweenPages() {
        val eh = ResearchSource.EH
        val page1 = listOf(item(eh, "1"), item(eh, "2"))
        val page2 = listOf(item(eh, "2"), item(eh, "3"))

        val merged = mergeSearchPage(page1, page2)

        assertEquals(listOf("eh:1", "eh:2", "eh:3"), merged.map { it.key })
    }

    @Test
    fun mergePageKeepsOrderAndDedupesInsidePage() {
        val eh = ResearchSource.EH
        val next = listOf(item(eh, "9"), item(eh, "8"), item(eh, "9"))

        val merged = mergeSearchPage(emptyList(), next)

        assertEquals(listOf("eh:9", "eh:8"), merged.map { it.key })
    }

    @Test
    fun sameIdOnDifferentSitesIsNotDeduped() {
        val merged = mergeSearchPage(
            listOf(item(ResearchSource.EH, "42")),
            listOf(item(ResearchSource.NHENTAI, "42")),
        )

        assertEquals(2, merged.size)
        assertEquals(setOf("eh:42", "nhentai:42"), merged.map { it.key }.toSet())
    }

    @Test
    fun dedupeInsideOnePageKeepsFirstOccurrence() {
        val eh = ResearchSource.EH
        val items = listOf(item(eh, "a"), item(eh, "b"), item(eh, "a"))

        assertEquals(listOf("eh:a", "eh:b"), dedupeSearchItems(items).map { it.key })
    }
}
