package com.moshy.drugcalc.server.http.plugins

import com.moshy.drugcalc.server.http.routing.HEARTBEAT_PATH
import com.moshy.drugcalc.server.http.routing.configureApiRoutes
import com.moshy.drugcalc.server.util.AppConfig
import io.ktor.server.application.*
import io.ktor.server.plugins.bodylimit.*
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.ratelimit.*
import io.ktor.server.request.path

/** Provider name for the shared, server-wide limit applied in [configureApiRoutes]. */
internal val GLOBAL_RATE_LIMIT = RateLimitName("AppThroughputRateLimiter")

/** Provider name for the dedicated per-client login endpoint limit. */
internal val LOGIN_RATE_LIMIT = RateLimitName("LoginRateLimiter")

/** install: [RequestBodyLimit], [RateLimit] */
internal fun Application.configureLimits() {
    val limits: AppConfig.Http.Limits by dependencies
    install(RequestBodyLimit) {
        bodyLimit {
            limits.requestBodyLimit
        }
    }
    install(RateLimit) {
        /* Applied to every request. The request key isolates each client by its
         * remote address (honoring X-Forwarded-For from the Caddy proxy), so one
         * client cannot consume another's budget.
         * Heartbeat requests have zero weight, exempting them from both buckets.
         */
        /* This will probably be reworked into just throughput should the app become large
         * enough for an api gateway and multiple workers because the rate limiting would have
         * to be applied prior to calling the worker.
         */
        global {
            requestKey { call -> call.request.origin.remoteAddress }
            requestWeight { call, _ -> if (call.isExemptFromRateLimit()) 0 else 1 }
            rateLimiter(
                limit = limits.clientRateLimit.num,
                refillPeriod = limits.clientRateLimit.time,
            )
        }
        // Applied to all routed endpoints via rateLimit(GLOBAL_RATE_LIMIT). This
        // bucket is shared by every client and caps total server throughput.
        register(GLOBAL_RATE_LIMIT) {
            rateLimiter(
                limit = limits.globalRateLimit.num,
                refillPeriod = limits.globalRateLimit.time,
            )
        }
        register(LOGIN_RATE_LIMIT) {
            requestKey { call -> call.request.origin.remoteAddress }
            rateLimiter(
                limit = limits.loginRateLimit.num,
                refillPeriod = limits.loginRateLimit.time,
            )
        }
    }
}

private fun ApplicationCall.isExemptFromRateLimit(): Boolean =
    request.path().trimEnd('/') in setOf(HEARTBEAT_PATH, METRICS_PATH)
