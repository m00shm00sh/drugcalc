package com.moshy.drugcalc.server.http.user

import com.moshy.drugcalc.server.util.AppConfig
import java.util.LinkedHashMap

/** Bounded, in-memory per-username login failure tracker with temporary lockout.
 *
 * Usernames are normalized (trimmed and lowercased) so casing/whitespace variants share a budget.
 * State is kept in an access-ordered LRU map bounded by [AppConfig.LoginThrottle.maxTrackedUsernames].
 * Successful login removes the entry, clearing both failure counts and lockouts.
 */
internal class LoginAttemptLimiter(
    private val config: AppConfig.LoginThrottle = AppConfig.LoginThrottle(),
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val failureWindowMs = config.failureWindow.inWholeMilliseconds.coerceAtLeast(1)
    private val lockoutMs = config.lockout.inWholeMilliseconds.coerceAtLeast(1)

    private data class AttemptState(
        var failures: Int = 0,
        var windowStartMs: Long = 0,
        var lockedUntilMs: Long = 0,
    )

    private val states = object : LinkedHashMap<String, AttemptState>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, AttemptState>?,
        ): Boolean = size > config.maxTrackedUsernames
    }

    /** Returns remaining lockout in milliseconds, or null when the username may attempt login. */
    fun retryAfterMillis(username: String): Long? = synchronized(states) {
        val key = normalize(username)
        val state = states[key] ?: return null
        val current = now()
        if (state.lockedUntilMs > current)
            return state.lockedUntilMs - current
        if (state.lockedUntilMs != 0L) {
            state.lockedUntilMs = 0
            state.failures = 0
            state.windowStartMs = current
        }
        if (state.failures == 0 || current - state.windowStartMs >= failureWindowMs) {
            states.remove(key)
        }
        null
    }

    fun recordFailure(username: String) {
        synchronized(states) {
            val key = normalize(username)
            val current = now()
            val state = states.getOrPut(key) { AttemptState(windowStartMs = current) }
            if (state.lockedUntilMs > current)
                return@synchronized
            if (current - state.windowStartMs >= failureWindowMs) {
                state.windowStartMs = current
                state.failures = 0
            }
            state.failures++
            if (state.failures >= config.maxFailures) {
                state.lockedUntilMs = current + lockoutMs
                state.failures = 0
            }
        }
    }

    fun recordSuccess(username: String) {
        synchronized(states) {
            states.remove(normalize(username))
        }
    }

    private fun normalize(username: String): String = username.trim().lowercase()
}
