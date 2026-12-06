package com.ehviewer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncRetryTest {
    @Test
    fun backoffGrowsExponentiallyThenGivesUp() {
        val policy = SyncRetry.Policy(maxAttempts = 4, baseDelayMs = 1_000)
        assertEquals(1_000L, SyncRetry.delayFor(0, policy = policy))
        assertEquals(2_000L, SyncRetry.delayFor(1, policy = policy))
        assertEquals(4_000L, SyncRetry.delayFor(2, policy = policy))
        assertNull(SyncRetry.delayFor(3, policy = policy), "最后一次尝试之后不该再等")
    }

    @Test
    fun serverRetryAfterWinsOverBackoff() {
        val policy = SyncRetry.Policy(maxAttempts = 4, baseDelayMs = 1_000)
        assertEquals(7_000L, SyncRetry.delayFor(0, retryAfterMs = 7_000, policy = policy))
    }

    @Test
    fun retryAfterIsCapped() {
        val policy = SyncRetry.Policy(maxAttempts = 4, retryAfterCapMs = 60_000)
        assertEquals(60_000L, SyncRetry.delayFor(0, retryAfterMs = 3_600_000, policy = policy))
    }

    @Test
    fun backoffIsCapped() {
        val policy = SyncRetry.Policy(maxAttempts = 12, baseDelayMs = 1_000, maxDelayMs = 8_000)
        assertEquals(8_000L, SyncRetry.delayFor(6, policy = policy))
        assertEquals(8_000L, SyncRetry.delayFor(10, policy = policy))
        assertNull(SyncRetry.delayFor(11, policy = policy), "次数用完就不再等")
    }

    @Test
    fun zeroOrNegativeRetryAfterFallsBackToBackoff() {
        val policy = SyncRetry.Policy(maxAttempts = 4, baseDelayMs = 1_000)
        assertEquals(1_000L, SyncRetry.delayFor(0, retryAfterMs = 0, policy = policy))
        assertEquals(1_000L, SyncRetry.delayFor(0, retryAfterMs = -5, policy = policy))
    }

    @Test
    fun policyRejectsNonsense() {
        // maxAttempts 至少 1，base 必须为正，cap 不能小于 base
        assertFailsWithInit { SyncRetry.Policy(maxAttempts = 0) }
        assertFailsWithInit { SyncRetry.Policy(baseDelayMs = 0) }
        assertFailsWithInit { SyncRetry.Policy(baseDelayMs = 5_000, maxDelayMs = 1_000) }
    }

    @Test
    fun onlyTransientStatusesAreRetriable() {
        assertTrue(SyncRetry.isRetriableStatus(429))
        assertTrue(SyncRetry.isRetriableStatus(408))
        assertTrue(SyncRetry.isRetriableStatus(500))
        assertTrue(SyncRetry.isRetriableStatus(503))
        assertTrue(SyncRetry.isRetriableStatus(599))
        assertFalse(SyncRetry.isRetriableStatus(401))
        assertFalse(SyncRetry.isRetriableStatus(403))
        assertFalse(SyncRetry.isRetriableStatus(404))
        assertFalse(SyncRetry.isRetriableStatus(400))
        assertFalse(SyncRetry.isRetriableStatus(200))
    }

    @Test
    fun parsesRetryAfterSeconds() {
        assertEquals(5_000L, SyncRetry.parseRetryAfterMs("5"))
        assertEquals(5_000L, SyncRetry.parseRetryAfterMs(" 5 "))
        assertEquals(0L, SyncRetry.parseRetryAfterMs("0"))
        assertNull(SyncRetry.parseRetryAfterMs(null))
        assertNull(SyncRetry.parseRetryAfterMs(""))
        assertNull(SyncRetry.parseRetryAfterMs("soon"))
        assertNull(SyncRetry.parseRetryAfterMs("Wed, 21 Oct 2015 07:28:00 GMT"))
        assertNull(SyncRetry.parseRetryAfterMs("-3"))
    }

    @Test
    fun parsesRetryAfterWithCap() {
        val policy = SyncRetry.Policy(retryAfterCapMs = 10_000)
        assertEquals(10_000L, SyncRetry.parseRetryAfterMs("3600", policy))
    }

    private fun assertFailsWithInit(block: () -> Unit) {
        val thrown = runCatching(block).exceptionOrNull()
        assertTrue(thrown is IllegalArgumentException, "expected IllegalArgumentException, got $thrown")
    }
}
