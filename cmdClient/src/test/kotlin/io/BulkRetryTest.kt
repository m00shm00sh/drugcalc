package com.moshy.drugcalc.cmdclient.io

import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.time.Duration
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
