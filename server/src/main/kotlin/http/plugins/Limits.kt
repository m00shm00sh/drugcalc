package com.moshy.drugcalc.server.http.plugins

import com.github.benmanes.caffeine.cache.*
import com.moshy.drugcalc.server.http.routing.HEARTBEAT_PATH
import com.moshy.drugcalc.server.util.AppConfig
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.plugins.bodylimit.*
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.ratelimit.RateLimiter
import io.ktor.server.request.path
import io.ktor.server.response.*
import io.ktor.util.AttributeKey
import kotlinx.coroutines.sync.*
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal enum class RateLimitBucket {
    CLIENT,
    GLOBAL,
    LOGIN,
    DATA_READ,
    GLOBAL_DATA_READ,
}

/**
 * Token bucket with an explicit refund path so bulk requests can consume their base slot
 * before authentication and their item slots after the body is decoded while still keeping
 * an all-or-nothing outcome.
 */
internal class ManagedRateLimiter(
    val limit: Int,
    private val refillPeriod: Duration,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : RateLimiter {
    private val mutex = Mutex()
    private val refillPeriodMillis = refillPeriod.inWholeMilliseconds.coerceAtLeast(1)
    private var remaining = limit
    private var lastRefillTimeMillis = clock()

    override suspend fun tryConsume(tokens: Int): RateLimiter.State = mutex.withLock {
        refillIfNeeded()
        if (tokens > remaining) {
            return@withLock RateLimiter.State.Exhausted(
                timeToWaitMillis().coerceAtLeast(0).milliseconds
            )
        }
        remaining -= tokens.coerceAtLeast(0)
        availableStateLocked()
    }

    suspend fun refund(tokens: Int) = mutex.withLock {
        if (tokens <= 0) return@withLock
        refillIfNeeded()
        remaining = (remaining.toLong() + tokens.toLong())
            .coerceAtMost(limit.toLong())
            .toInt()
    }

    suspend fun availableState(): RateLimiter.State = mutex.withLock {
        refillIfNeeded()
        availableStateLocked()
    }

    private fun availableStateLocked() =
        RateLimiter.State.Available(remaining, limit, lastRefillTimeMillis + refillPeriodMillis)

    private fun refillIfNeeded() {
        if (timeToWaitMillis() <= 0) {
            remaining = limit
            lastRefillTimeMillis = clock()
        }
    }

    private fun timeToWaitMillis() = refillPeriodMillis - (clock() - lastRefillTimeMillis)
}

internal class RateLimitCallEntry(
    val bucket: RateLimitBucket,
    val limiter: ManagedRateLimiter,
    val baseWeight: Int,
) {
    var state: RateLimiter.State? = null
}

internal class RateLimitCallState {
    val entries: MutableList<RateLimitCallEntry> = ArrayList()

    fun add(bucket: RateLimitBucket, limiter: ManagedRateLimiter, baseWeight: Int): RateLimitCallEntry {
        entries.removeAll { it.bucket == bucket }
        return RateLimitCallEntry(bucket, limiter, baseWeight).also(entries::add)
    }
}

private val RATE_LIMIT_CALL_STATE_KEY =
    AttributeKey<RateLimitCallState>("DrugCalcRateLimitCallState")

private fun ApplicationCall.rateLimitCallState(): RateLimitCallState =
    attributes.getOrNull(RATE_LIMIT_CALL_STATE_KEY) ?: RateLimitCallState().also {
        attributes.put(RATE_LIMIT_CALL_STATE_KEY, it)
    }

/**
 * Owns the token bucket instances used by the rate-limit plugin and route handlers so base
 * request slots and post-auth bulk item slots are charged against the same buckets.
 */
internal class BulkRateLimitService(
    limits: AppConfig.Http.Limits,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val globalLimiter = ManagedRateLimiter(
        limits.globalRateLimit.num,
        limits.globalRateLimit.time,
        clock,
    )
    private val clientLimiters: Cache<String, ManagedRateLimiter> =
        limiterCache(limits.clientRateLimit, clock)
    private val loginLimiters: Cache<String, ManagedRateLimiter> =
        limiterCache(limits.loginRateLimit, clock)
    private val globalDataReadLimiter = ManagedRateLimiter(
        limits.globalDataReadRateLimit.num,
        limits.globalDataReadRateLimit.time,
        clock,
    )
    private val dataReadLimiters: Cache<String, ManagedRateLimiter> =
        limiterCache(limits.dataReadRateLimit, clock)

    private val clientLimits = limits.clientRateLimit
    private val loginLimits = limits.loginRateLimit
    private val dataReadLimits = limits.dataReadRateLimit

    fun limiterFor(bucket: RateLimitBucket, key: Any): ManagedRateLimiter = when (bucket) {
        RateLimitBucket.GLOBAL -> globalLimiter
        RateLimitBucket.CLIENT ->
            clientLimiters.get(key.toString()) {
                ManagedRateLimiter(clientLimits.num, clientLimits.time, clock)
            }
        RateLimitBucket.LOGIN ->
            loginLimiters.get(key.toString()) {
                ManagedRateLimiter(loginLimits.num, loginLimits.time, clock)
            }
        RateLimitBucket.DATA_READ ->
            dataReadLimiters.get(key.toString()) {
                ManagedRateLimiter(dataReadLimits.num, dataReadLimits.time, clock)
            }
        RateLimitBucket.GLOBAL_DATA_READ -> globalDataReadLimiter
    }

    /**
     * Charges the remaining item slots for a bulk operation after authentication/decoding.
     *
     * The base request slot was already consumed before authentication. If any bucket cannot
     * cover the full item count, all item and base charges from this request are refunded so
     * rejected requests consume no slots.
     */
    suspend fun chargeBulkItems(call: ApplicationCall, items: Int): Boolean {
        val state = call.attributes.getOrNull(RATE_LIMIT_CALL_STATE_KEY) ?: return true
        val extra = maxOf(1, items) - 1
        if (extra <= 0) return true

        val entries = state.entries
        val consumedExtra = ArrayList<RateLimitCallEntry>()
        var failedEntry: RateLimitCallEntry? = null
        var failedWait: Duration? = null
        for (entry in entries) {
            if (entry.baseWeight == 0) continue
            when (val result = entry.limiter.tryConsume(extra)) {
                is RateLimiter.State.Available -> {
                    consumedExtra.add(entry)
                    entry.state = result
                }

                is RateLimiter.State.Exhausted -> {
                    failedEntry = entry
                    failedWait = result.toWait
                    break
                }
            }
        }
        if (failedEntry == null) return true

        for (entry in entries) {
            val refund = entry.baseWeight + if (entry in consumedExtra) extra else 0
            if (refund > 0) entry.limiter.refund(refund)
        }
        for (entry in entries) {
            entry.state = if (entry === failedEntry) {
                RateLimiter.State.Exhausted(failedWait ?: Duration.ZERO)
            } else {
                entry.limiter.availableState()
            }
        }
        return false
    }

    /**
     * Reserves item slots for a data GET across the per-client and global read buckets.
     *
     * The base request slot was already consumed before authentication. If either read bucket
     * cannot cover the full reservation, all item and base charges from this request are refunded
     * so rejected reads consume no slots.
     */
    suspend fun chargeDataReadItems(call: ApplicationCall, items: Int): Boolean {
        val state = call.attributes.getOrNull(RATE_LIMIT_CALL_STATE_KEY) ?: return true
        val dataReadEntries = ensureDataReadEntries(call, state)
        val consumed = ArrayList<RateLimitCallEntry>()
        var failedEntry: RateLimitCallEntry? = null
        var failedWait: Duration? = null
        for (entry in dataReadEntries) {
            when (val result = entry.limiter.tryConsume(items)) {
                is RateLimiter.State.Available -> {
                    consumed.add(entry)
                    entry.state = result
                }

                is RateLimiter.State.Exhausted -> {
                    failedEntry = entry
                    failedWait = result.toWait
                    break
                }
            }
        }
        if (failedEntry == null) return true

        for (entry in state.entries) {
            val refund = if (entry in dataReadEntries) {
                if (entry in consumed) items else 0
            } else {
                entry.baseWeight
            }
            if (refund > 0) entry.limiter.refund(refund)
        }
        for (entry in state.entries) {
            entry.state = if (entry === failedEntry) {
                RateLimiter.State.Exhausted(failedWait ?: Duration.ZERO)
            } else {
                entry.limiter.availableState()
            }
        }
        return false
    }

    /**
     * Returns unused item reservation slots after a successful data read, or refunds the whole
     * reservation when the read fails before producing a response.
     */
    suspend fun reconcileDataReadItems(call: ApplicationCall, reserved: Int, actual: Int) {
        val refund = reserved - actual
        if (refund <= 0) return
        val state = call.attributes.getOrNull(RATE_LIMIT_CALL_STATE_KEY) ?: return
        for (entry in state.entries) {
            if (entry.bucket != RateLimitBucket.DATA_READ &&
                entry.bucket != RateLimitBucket.GLOBAL_DATA_READ
            ) continue
            entry.limiter.refund(refund)
            entry.state = entry.limiter.availableState()
        }
    }

    suspend fun refundDataReadItems(call: ApplicationCall, reserved: Int) =
        reconcileDataReadItems(call, reserved, actual = 0)

    private fun ensureDataReadEntries(
        call: ApplicationCall,
        state: RateLimitCallState,
    ): List<RateLimitCallEntry> {
        val remoteAddress = call.request.origin.remoteAddress
        val bucketKeys = listOf(
            RateLimitBucket.DATA_READ to remoteAddress,
            RateLimitBucket.GLOBAL_DATA_READ to Unit,
        )
        return bucketKeys.map { (bucket, key) ->
            state.entries.firstOrNull { it.bucket == bucket }
                ?: state.add(bucket, limiterFor(bucket, key), baseWeight = 0)
        }
    }

    private fun limiterCache(
        rateLimit: AppConfig.Http.Limits.RateLimit,
        clock: () -> Long,
    ): Cache<String, ManagedRateLimiter> =
        Caffeine.newBuilder()
            // Active buckets are accessed on every request; idle buckets can be recreated
            // as full buckets once at least one refill period has elapsed since last use.
            .expireAfterAccess(
                rateLimit.time.inWholeMilliseconds.coerceAtLeast(1) * 2,
                TimeUnit.MILLISECONDS,
            )
            .build()
}

/** Returns true when [items] slots were charged; otherwise responds with 429 Too Many Requests. */
internal suspend fun ApplicationCall.consumeBulkRateLimit(
    rateLimits: BulkRateLimitService,
    items: Int,
): Boolean {
    if (rateLimits.chargeBulkItems(this, items)) return true
    respond(HttpStatusCode.TooManyRequests)
    return false
}

internal class DataReadRateLimitExceeded : RuntimeException()

/** Charges [items] exact data-read slots or throws [DataReadRateLimitExceeded] for a 429 response. */
internal suspend fun ApplicationCall.consumeDataReadRateLimit(
    rateLimits: BulkRateLimitService,
    items: Int,
) {
    if (!rateLimits.chargeDataReadItems(this, items))
        throw DataReadRateLimitExceeded()
}

/** Reserves [reservedItems] read slots before [block] and reconciles them to [costOf] on success. */
internal suspend inline fun <T> ApplicationCall.withDataReadRateLimit(
    rateLimits: BulkRateLimitService,
    reservedItems: Int,
    crossinline costOf: (T) -> Int,
    crossinline block: suspend () -> T,
): T {
    if (!rateLimits.chargeDataReadItems(this, reservedItems))
        throw DataReadRateLimitExceeded()
    val result = try {
        block()
    } catch (t: Throwable) {
        rateLimits.refundDataReadItems(this, reservedItems)
        throw t
    }
    rateLimits.reconcileDataReadItems(this, reservedItems, costOf(result))
    return result
}

/** install: [RequestBodyLimit], [RateLimitPlugin] */
internal fun Application.configureLimits() {
    val limits: AppConfig.Http.Limits by dependencies
    val rateLimits: BulkRateLimitService by dependencies
    install(RequestBodyLimit) {
        bodyLimit {
            limits.requestBodyLimit
        }
    }
    install(RateLimitPlugin) {
        service = rateLimits
    }
}

private const val LOGIN_PATH = "/api/login"

private class RateLimitPluginConfig {
    lateinit var service: BulkRateLimitService
}

private val RateLimitPlugin = createApplicationPlugin("DrugCalcRateLimit", ::RateLimitPluginConfig) {
    val service = pluginConfig.service
    onCall { call ->
        if (call.isExemptFromRateLimit()) return@onCall
        val remoteAddress = call.request.origin.remoteAddress
        val path = call.request.path().trimEnd('/')
        val buckets = buildList {
            add(RateLimitBucket.CLIENT to remoteAddress)
            add(RateLimitBucket.GLOBAL to Unit)
            if (path == LOGIN_PATH)
                add(RateLimitBucket.LOGIN to remoteAddress)
        }
        for ((bucket, key) in buckets) {
            val limiter = service.limiterFor(bucket, key)
            val entry = call.rateLimitCallState().add(bucket, limiter, baseWeight = 1)
            val state = limiter.tryConsume(1)
            entry.state = state
            if (state is RateLimiter.State.Exhausted) {
                call.respond(HttpStatusCode.TooManyRequests)
                return@onCall
            }
        }
    }
    onCallRespond { call -> call.writeRateLimitHeaders() }
}

private fun ApplicationCall.writeRateLimitHeaders() {
    val state = attributes.getOrNull(RATE_LIMIT_CALL_STATE_KEY) ?: return
    val entries = state.entries
    val exhausted = entries.firstOrNull { it.state is RateLimiter.State.Exhausted }
    if (exhausted != null) {
        val entryState = exhausted.state as RateLimiter.State.Exhausted
        response.headers.appendIfAbsent(
            "X-RateLimit-Limit",
            exhausted.limiter.limit.toString(),
        )
        response.headers.appendIfAbsent("X-RateLimit-Remaining", "0")
        response.headers.appendIfAbsent(
            HttpHeaders.RetryAfter,
            entryState.toWait.formatHeaderSeconds(),
        )
        return
    }
    val available = entries
        .mapNotNull { entry ->
            (entry.state as? RateLimiter.State.Available)?.let { entry to it }
        }
        .minByOrNull { (_, entryState) -> entryState.remainingTokens }
        ?: return
    val (_, entryState) = available
    response.headers.appendIfAbsent(
        "X-RateLimit-Limit",
        entryState.limit.toString(),
    )
    response.headers.appendIfAbsent(
        "X-RateLimit-Remaining",
        entryState.remainingTokens.toString(),
    )
    response.headers.appendIfAbsent(
        "X-RateLimit-Reset",
        entryState.refillAtTimeMillis.formatHeaderSeconds(),
    )
}

private fun ApplicationCall.isExemptFromRateLimit(): Boolean =
    request.path().trimEnd('/') in setOf(HEARTBEAT_PATH, METRICS_PATH)

private fun Long.formatHeaderSeconds(): String = ((this + 999) / 1000).toString()

private fun Duration.formatHeaderSeconds(): String =
    inWholeMilliseconds.formatHeaderSeconds()
