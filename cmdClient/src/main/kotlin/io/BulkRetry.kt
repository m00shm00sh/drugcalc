package com.moshy.drugcalc.cmdclient.io

import kotlinx.coroutines.*
import kotlin.random.Random
import kotlin.time.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal data class BulkRetryPolicy(
    val maxConsecutiveNoProgress: Int = 3,
    val maxSingleWait: Duration = 30.seconds,
    val maxTotalWaitPerChunk: Duration = 60.seconds,
    val fallbackBackoff: List<Duration> = listOf(1.seconds, 2.seconds, 4.seconds),
    val jitterMillis: Long = 100L,
) {
    init {
        require(maxConsecutiveNoProgress > 0) {
            "maxConsecutiveNoProgress must be positive"
        }
        require(maxSingleWait.isPositive()) { "maxSingleWait must be positive" }
        require(maxTotalWaitPerChunk.isPositive()) {
            "maxTotalWaitPerChunk must be positive"
        }
        require(fallbackBackoff.isNotEmpty() && fallbackBackoff.all { it.isPositive() }) {
            "fallbackBackoff must contain positive durations"
        }
        require(jitterMillis >= 0) { "jitterMillis must be nonnegative" }
    }

    companion object {
        val DEFAULT = BulkRetryPolicy()
    }
}

internal sealed interface BulkPushStop {
    val message: String

    data class RateLimited(
        override val message: String,
        val retryAfter: Duration? = null,
    ) : BulkPushStop

    data class Failed(val error: Throwable) : BulkPushStop {
        override val message: String get() = error.message ?: error::class.simpleName ?: "error"
    }
}

internal data class BulkPushResult<K, V>(
    val applied: Int,
    val remaining: Map<K, V>,
    val stop: BulkPushStop? = null,
)

internal data class BulkFetchResult<T>(
    val items: List<T>,
    val stop: BulkPushStop? = null,
)

internal class RateLimitRetryTracker(
    private val policy: BulkRetryPolicy,
    private val sleep: (suspend (Duration) -> Unit)?,
) {
    private var consecutiveNoProgress = 0
    private var waited = Duration.ZERO

    fun reset() {
        consecutiveNoProgress = 0
        waited = Duration.ZERO
    }

    /**
     * Applies the bounded wait/abort policy after a 429.
     *
     * Returns an abort stop when the retry budget is exhausted; returns null after sleeping
     * when the caller may retry.
     */
    suspend fun waitAfter(error: RateLimitedException): BulkPushStop.RateLimited? {
        val limit = error.limit
        if (limit != null && limit <= 0) {
            return BulkPushStop.RateLimited(
                "rate-limit capacity is $limit slots",
                error.retryAfter,
            )
        }
        consecutiveNoProgress++
        if (consecutiveNoProgress >= policy.maxConsecutiveNoProgress) {
            return abort(
                "rate limited $consecutiveNoProgress consecutive times " +
                    "(limit=${error.limit ?: "?"}, remaining=${error.remaining ?: "?"})",
                error,
            )
        }

        val baseWait = error.retryAfter
            ?.takeIf { it.isPositive() }
            ?: policy.fallbackBackoff[
                (consecutiveNoProgress - 1).coerceAtMost(policy.fallbackBackoff.lastIndex)
            ]
        if (baseWait > policy.maxSingleWait) {
            return abort(
                "retry wait $baseWait exceeds maximum ${policy.maxSingleWait}",
                error,
            )
        }

        val actualWait = if (policy.jitterMillis == 0L) baseWait else {
            baseWait + Random.nextLong(policy.jitterMillis + 1).milliseconds
        }
        if (waited + actualWait > policy.maxTotalWaitPerChunk) {
            return abort(
                "rate-limit wait budget exceeded " +
                    "(${waited + actualWait} > ${policy.maxTotalWaitPerChunk})",
                error,
            )
        }

        if (sleep != null) sleep(actualWait) else delay(actualWait)
        waited += actualWait
        return null
    }

    private fun abort(
        reason: String,
        error: RateLimitedException,
    ) = BulkPushStop.RateLimited(reason, error.retryAfter)
}


/**
 * Fetches all pages from a cursor-paginated endpoint while preserving pages already collected
 * when retries stop.
 *
 * [fetchPage] receives the last successfully fetched item (or null for the first page) and the
 * requested page size (or null to use the server default). When [pageSize] is supplied, the first
 * request still omits the limit so the server applies its configured default, then later requests
 * use that page size. A 429 with a smaller capacity shrinks the page size and retries the same
 * cursor without waiting; other 429s share the bounded wait policy used by bulk writes.
 */
internal suspend fun <T> fetchAllPages(
    policy: BulkRetryPolicy = BulkRetryPolicy.DEFAULT,
    sleep: (suspend (Duration) -> Unit)? = null,
    pageSize: Int? = null,
    fetchPage: suspend (after: T?, limit: Int?) -> List<T>,
): BulkFetchResult<T> {
    val items = ArrayList<T>()
    var cursor: T? = null
    var knownPageSize = pageSize?.takeIf { it > 0 }
    var requestedLimit: Int? = null
    val tracker = RateLimitRetryTracker(policy, sleep)

    while (true) {
        val page = try {
            fetchPage(cursor, requestedLimit)
        } catch (e: RateLimitedException) {
            val limit = e.limit
            if (limit != null && limit <= 0) {
                return BulkFetchResult(
                    items,
                    BulkPushStop.RateLimited("rate-limit capacity is $limit slots", e.retryAfter),
                )
            }
            if (limit != null && knownPageSize != null && knownPageSize > limit) {
                knownPageSize = maxOf(1, limit)
                requestedLimit = knownPageSize
                tracker.reset()
                continue
            }
            if (limit != null && requestedLimit != null && requestedLimit > limit) {
                requestedLimit = maxOf(1, limit)
                knownPageSize = requestedLimit
                tracker.reset()
                continue
            }
            tracker.waitAfter(e)?.let { stop ->
                return BulkFetchResult(items, stop)
            }
            continue
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return BulkFetchResult(items, BulkPushStop.Failed(e))
        }

        if (page.isEmpty()) return BulkFetchResult(items)
        items.addAll(page)
        if (knownPageSize == null) knownPageSize = page.size
        if (page.size < knownPageSize) return BulkFetchResult(items)
        cursor = page.last()
        requestedLimit = knownPageSize
        tracker.reset()
    }
}

/**
 * Sends entries in chunks, removing successful entries from the returned pending map.
 *
 * A 429 response with a lower known limit shrinks the chunk immediately (the server refunds
 * rejected requests). Other 429 responses go through the bounded retry tracker. Other errors
 * are returned with already-achieved progress preserved in the remaining map.
 */
internal suspend fun <K, V> pushMapWithRetry(
    pending: Map<K, V>,
    policy: BulkRetryPolicy = BulkRetryPolicy.DEFAULT,
    sleep: (suspend (Duration) -> Unit)? = null,
    sendChunk: suspend (Map<K, V>) -> Unit,
): BulkPushResult<K, V> {
    val remaining = LinkedHashMap(pending)
    if (remaining.isEmpty()) return BulkPushResult(0, remaining)

    var chunkSize = remaining.size
    var applied = 0
    val tracker = RateLimitRetryTracker(policy, sleep)

    while (remaining.isNotEmpty()) {
        val chunk = LinkedHashMap<K, V>(minOf(chunkSize, remaining.size))
        for ((key, value) in remaining) {
            if (chunk.size >= chunkSize) break
            chunk[key] = value
        }

        try {
            sendChunk(chunk)
            chunk.keys.forEach(remaining::remove)
            applied += chunk.size
            tracker.reset()
        } catch (e: RateLimitedException) {
            val limit = e.limit
            if (limit != null && limit <= 0) {
                return BulkPushResult(
                    applied,
                    remaining,
                    BulkPushStop.RateLimited("rate-limit capacity is $limit slots", e.retryAfter),
                )
            }
            if (limit != null && chunk.size > limit) {
                chunkSize = maxOf(1, limit)
                tracker.reset()
                continue
            }
            tracker.waitAfter(e)?.let { stop ->
                return BulkPushResult(applied, remaining, stop)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return BulkPushResult(applied, remaining, BulkPushStop.Failed(e))
        }
    }
    return BulkPushResult(applied, remaining)
}

/** Runs a single rate-limited operation with the same bounded retry policy as bulk writes. */
internal suspend fun runWithRateLimitRetry(
    policy: BulkRetryPolicy = BulkRetryPolicy.DEFAULT,
    sleep: (suspend (Duration) -> Unit)? = null,
    block: suspend () -> Unit,
): BulkPushStop? {
    val tracker = RateLimitRetryTracker(policy, sleep)
    while (true) {
        try {
            block()
            return null
        } catch (e: RateLimitedException) {
            tracker.waitAfter(e)?.let { return it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return BulkPushStop.Failed(e)
        }
    }
}

