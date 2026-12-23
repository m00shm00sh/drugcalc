package com.moshy.drugcalc.server.http.plugins

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import com.moshy.drugcalc.server.http.routing.HEARTBEAT_PATH
import com.moshy.drugcalc.server.util.AppConfig
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.*
import io.ktor.server.plugins.bodylimit.*
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.ratelimit.RateLimiter
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.response.appendIfAbsent
import io.ktor.util.AttributeKey
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal enum class RateLimitBucket {
    CLIENT,
    GLOBAL,
    LOGIN,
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

    private val clientLimits = limits.clientRateLimit
    private val loginLimits = limits.loginRateLimit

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
    for (entry in state.entries) {
        when (val entryState = entry.state) {
            is RateLimiter.State.Available -> {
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

            is RateLimiter.State.Exhausted -> {
                response.headers.appendIfAbsent(
                    "X-RateLimit-Limit",
                    entry.limiter.limit.toString(),
                )
                response.headers.appendIfAbsent(
                    "X-RateLimit-Remaining",
                    "0",
                )
                response.headers.appendIfAbsent(
                    HttpHeaders.RetryAfter,
                    entryState.toWait.formatHeaderSeconds(),
                )
            }

            null -> {}
        }
    }
}

private fun ApplicationCall.isExemptFromRateLimit(): Boolean =
    request.path().trimEnd('/') in setOf(HEARTBEAT_PATH, METRICS_PATH)

private fun Long.formatHeaderSeconds(): String = ((this + 999) / 1000).toString()

private fun Duration.formatHeaderSeconds(): String =
    inWholeMilliseconds.formatHeaderSeconds()
