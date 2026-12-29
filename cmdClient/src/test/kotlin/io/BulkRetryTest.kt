package com.moshy.drugcalc.cmdclient.io

import io.ktor.http.*
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.time.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal class BulkRetryTest {
    private fun rateLimited(
        retryAfter: Duration? = 1.seconds,
        limit: Int? = 2,
        remaining: Int? = 0,
    ) = RateLimitedException(retryAfter, limit, remaining, "")

    private fun BulkPushStop?.assertRateLimited(): BulkPushStop.RateLimited {
        assertTrue(this is BulkPushStop.RateLimited, "expected RateLimited stop but got $this")
        return this as BulkPushStop.RateLimited
    }


    @Test
    fun `parses rate-limit metadata from response headers`() {
        val headers = Headers.build {
            append(HttpHeaders.RetryAfter, "3")
            append("X-RateLimit-Limit", "10")
            append("X-RateLimit-Remaining", "0")
        }

        val e = rateLimitedException(headers, "slow down")

        assertEquals(3.seconds, e.retryAfter)
        assertEquals(10, e.limit)
        assertEquals(0, e.remaining)
        assertTrue(e.message!!.contains("slow down"))
        assertTrue(e.message!!.contains("retry after 3s"))
    }

    @Test
    fun `shrinks chunk size from rate-limit header without waiting`() = runTest {
        val pending = linkedMapOf("a" to 1, "b" to 2, "c" to 3, "d" to 4, "e" to 5)
        val sentSizes = mutableListOf<Int>()
        val waits = mutableListOf<Duration>()

        val result = pushMapWithRetry(
            pending,
            BulkRetryPolicy(jitterMillis = 0),
            sleep = { waits.add(it) },
        ) { chunk ->
            sentSizes.add(chunk.size)
            if (chunk.size > 2) throw rateLimited(limit = 2)
        }

        assertEquals(listOf(5, 2, 2, 1), sentSizes)
        assertTrue(waits.isEmpty())
        assertEquals(5, result.applied)
        assertTrue(result.remaining.isEmpty())
        assertNull(result.stop)
    }

    @Test
    fun `aborts after repeated zero-slot responses without progress`() = runTest {
        val waits = mutableListOf<Duration>()
        var calls = 0
        val policy = BulkRetryPolicy(
            maxConsecutiveNoProgress = 3,
            maxSingleWait = 30.seconds,
            maxTotalWaitPerChunk = 60.seconds,
            fallbackBackoff = listOf(1.seconds),
            jitterMillis = 0,
        )

        val result = pushMapWithRetry(
            linkedMapOf("a" to 1, "b" to 2),
            policy,
            sleep = { waits.add(it) },
        ) {
            calls++
            throw rateLimited(retryAfter = 1.seconds, limit = 2, remaining = 0)
        }

        assertEquals(3, calls)
        assertEquals(listOf(1.seconds, 1.seconds), waits)
        assertEquals(0, result.applied)
        assertEquals(setOf("a", "b"), result.remaining.keys)
        val stop = result.stop.assertRateLimited()
        assertTrue(stop.message.contains("3 consecutive"))
        assertEquals(1.seconds, stop.retryAfter)
    }

    @Test
    fun `successful retry resets no-progress counter`() = runTest {
        val waits = mutableListOf<Duration>()
        var firstChunkFailures = 1
        val sentSizes = mutableListOf<Int>()
        val policy = BulkRetryPolicy(
            maxConsecutiveNoProgress = 3,
            maxSingleWait = 30.seconds,
            maxTotalWaitPerChunk = 60.seconds,
            fallbackBackoff = listOf(1.seconds),
            jitterMillis = 0,
        )

        val result = pushMapWithRetry(
            linkedMapOf("a" to 1, "b" to 2, "c" to 3, "d" to 4),
            policy,
            sleep = { waits.add(it) },
        ) { chunk ->
            sentSizes.add(chunk.size)
            if (chunk.size > 2) throw rateLimited(retryAfter = null, limit = 2)
            if (chunk.keys.first() == "a" && firstChunkFailures-- > 0) {
                throw rateLimited(retryAfter = 1.seconds, limit = 2)
            }
        }

        assertEquals(listOf(4, 2, 2, 2), sentSizes)
        assertEquals(listOf(1.seconds), waits)
        assertEquals(4, result.applied)
        assertTrue(result.remaining.isEmpty())
        assertNull(result.stop)
    }

    @Test
    fun `aborts when single wait exceeds policy maximum`() = runTest {
        val waits = mutableListOf<Duration>()
        val policy = BulkRetryPolicy(
            maxSingleWait = 5.seconds,
            maxTotalWaitPerChunk = 60.seconds,
            jitterMillis = 0,
        )
        var calls = 0

        val result = pushMapWithRetry(
            linkedMapOf("a" to 1),
            policy,
            sleep = { waits.add(it) },
        ) {
            calls++
            throw rateLimited(retryAfter = 10.seconds, limit = 1)
        }

        assertEquals(1, calls)
        assertTrue(waits.isEmpty())
        val stop = result.stop.assertRateLimited()
        assertTrue(stop.message.contains("exceeds maximum"))
        assertEquals(10.seconds, stop.retryAfter)
    }

    @Test
    fun `aborts when total wait budget would be exceeded`() = runTest {
        val waits = mutableListOf<Duration>()
        val policy = BulkRetryPolicy(
            maxConsecutiveNoProgress = 5,
            maxSingleWait = 30.seconds,
            maxTotalWaitPerChunk = 1500.milliseconds,
            jitterMillis = 0,
        )
        var calls = 0

        val result = pushMapWithRetry(
            linkedMapOf("a" to 1),
            policy,
            sleep = { waits.add(it) },
        ) {
            calls++
            throw rateLimited(retryAfter = 1.seconds, limit = 1)
        }

        assertEquals(2, calls)
        assertEquals(listOf(1.seconds), waits)
        val stop = result.stop.assertRateLimited()
        assertTrue(stop.message.contains("budget"))
    }

    @Test
    fun `aborts immediately when rate-limit capacity is zero`() = runTest {
        val waits = mutableListOf<Duration>()
        var calls = 0

        val result = pushMapWithRetry(
            linkedMapOf("a" to 1),
            BulkRetryPolicy(jitterMillis = 0),
            sleep = { waits.add(it) },
        ) {
            calls++
            throw rateLimited(limit = 0)
        }

        assertEquals(1, calls)
        assertTrue(waits.isEmpty())
        val stop = result.stop.assertRateLimited()
        assertTrue(stop.message.contains("capacity is 0"))
    }

    @Test
    fun `uses exponential fallback backoff when retry-after is missing`() = runTest {
        val waits = mutableListOf<Duration>()
        val policy = BulkRetryPolicy(
            maxConsecutiveNoProgress = 3,
            maxSingleWait = 30.seconds,
            maxTotalWaitPerChunk = 60.seconds,
            fallbackBackoff = listOf(1.seconds, 2.seconds),
            jitterMillis = 0,
        )
        var calls = 0

        val result = pushMapWithRetry(
            linkedMapOf("a" to 1),
            policy,
            sleep = { waits.add(it) },
        ) {
            calls++
            throw RateLimitedException(null, 1, 0, "")
        }

        assertEquals(3, calls)
        assertEquals(listOf(1.seconds, 2.seconds), waits)
        assertNotNull(result.stop)
    }

    @Test
    fun `non-rate-limit failure preserves completed chunks`() = runTest {
        val sent = mutableListOf<Set<String>>()
        val result = pushMapWithRetry(
            linkedMapOf("a" to 1, "b" to 2, "c" to 3),
            BulkRetryPolicy(jitterMillis = 0),
        ) { chunk ->
            sent.add(chunk.keys)
            when {
                chunk.size > 2 -> throw rateLimited(retryAfter = null, limit = 2)
                "c" in chunk -> throw IllegalArgumentException("bad entry")
            }
        }

        assertEquals(listOf(setOf("a", "b", "c"), setOf("a", "b"), setOf("c")), sent)
        assertEquals(2, result.applied)
        assertEquals(setOf("c"), result.remaining.keys)
        val stop = result.stop
        assertTrue(stop is BulkPushStop.Failed)
        assertEquals("bad entry", (stop as BulkPushStop.Failed).error.message)
    }

    @Test
    fun `fetchAllPages follows cursors and stops on a short final page`() = runTest {
        val calls = mutableListOf<Pair<String?, Int?>>()
        val result = fetchAllPages<String>(
            BulkRetryPolicy(jitterMillis = 0),
            pageSize = 2,
        ) { after, limit ->
            calls.add(after to limit)
            when (after) {
                null -> listOf("a", "b")
                "b" -> listOf("c")
                else -> fail("unexpected cursor $after")
            }
        }

        assertEquals(listOf("a", "b", "c"), result.items)
        assertNull(result.stop)
        assertEquals(listOf(null to null, "b" to 2), calls)
    }

    @Test
    fun `fetchAllPages shrinks page size from a smaller rate-limit capacity`() = runTest {
        val calls = mutableListOf<Pair<String?, Int?>>()
        val waits = mutableListOf<Duration>()
        val firstCalls = mutableListOf<Int>()

        val result = fetchAllPages<String>(
            BulkRetryPolicy(jitterMillis = 0),
            sleep = { waits.add(it) },
            pageSize = 20,
        ) { after, limit ->
            calls.add(after to limit)
            if (after == null && firstCalls.isEmpty()) {
                firstCalls.add(1)
                throw rateLimited(retryAfter = 1.seconds, limit = 2)
            }
            if (after == null) listOf("a", "b") else listOf("c")
        }

        assertEquals(listOf("a", "b", "c"), result.items)
        assertNull(result.stop)
        assertTrue(waits.isEmpty())
        assertEquals(listOf(null to null, null to 2, "b" to 2), calls)
    }

    @Test
    fun `fetchAllPages preserves pages after bounded rate limits`() = runTest {
        val waits = mutableListOf<Duration>()
        val policy = BulkRetryPolicy(
            maxConsecutiveNoProgress = 2,
            maxSingleWait = 30.seconds,
            maxTotalWaitPerChunk = 60.seconds,
            fallbackBackoff = listOf(1.seconds),
            jitterMillis = 0,
        )

        val result = fetchAllPages<String>(
            policy,
            sleep = { waits.add(it) },
            pageSize = 2,
        ) { after, _ ->
            if (after == null) listOf("a", "b")
            else throw rateLimited(retryAfter = 1.seconds, limit = 2)
        }

        assertEquals(listOf("a", "b"), result.items)
        assertEquals(listOf(1.seconds), waits)
        val stop = result.stop.assertRateLimited()
        assertTrue(stop.message.contains("2 consecutive"))
    }

    @Test
    fun `fetchAllPages fails immediately for zero capacity and preserves pages`() = runTest {
        val result = fetchAllPages<String>(
            BulkRetryPolicy(jitterMillis = 0),
            pageSize = 2,
        ) { after, _ ->
            if (after == null) listOf("a", "b")
            else throw rateLimited(limit = 0)
        }

        assertEquals(listOf("a", "b"), result.items)
        val stop = result.stop.assertRateLimited()
        assertTrue(stop.message.contains("capacity is 0"))
    }

    @Test
    fun `fetchAllPages preserves pages on non-rate failure`() = runTest {
        val result = fetchAllPages<String>(
            BulkRetryPolicy(jitterMillis = 0),
            pageSize = 2,
        ) { after, _ ->
            if (after == null) listOf("a", "b")
            else throw IllegalStateException("bad page")
        }

        assertEquals(listOf("a", "b"), result.items)
        val stop = result.stop
        assertTrue(stop is BulkPushStop.Failed)
        assertEquals("bad page", (stop as BulkPushStop.Failed).error.message)
    }

    @Test
    fun `fetchAllPages continues until an empty page when page size is unknown`() = runTest {
        var call = 0
        val result = fetchAllPages<String>(
            BulkRetryPolicy(jitterMillis = 0),
        ) { _, _ ->
            when (call++) {
                0 -> listOf("a", "b")
                1 -> listOf("c", "d")
                else -> emptyList()
            }
        }

        assertEquals(listOf("a", "b", "c", "d"), result.items)
        assertNull(result.stop)
    }

    @Test
    fun `single operation retry succeeds after bounded rate limits`() = runTest {
        val waits = mutableListOf<Duration>()
        var attempts = 0
        val policy = BulkRetryPolicy(jitterMillis = 0)

        val stop = runWithRateLimitRetry(policy, sleep = { waits.add(it) }) {
            attempts++
            if (attempts < 3) throw rateLimited(retryAfter = 1.seconds, limit = 1)
        }

        assertNull(stop)
        assertEquals(3, attempts)
        assertEquals(listOf(1.seconds, 1.seconds), waits)
    }
}
