package com.moshy.drugcalc.server.http.user

import com.moshy.drugcalc.server.util.AppConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

internal class LoginAttemptLimiterTest {
    @Test
    fun `repeated failures normalize username and lock out temporarily`() {
        var clock = 0L
        val limiter = LoginAttemptLimiter(
            AppConfig.LoginThrottle(
                maxFailures = 2,
                failureWindow = 1.minutes,
                lockout = 30_000.milliseconds,
            ),
            now = { clock },
        )

        assertNull(limiter.retryAfterMillis("Alice"))
        limiter.recordFailure("Alice")
        assertNull(limiter.retryAfterMillis(" ALICE "))
        limiter.recordFailure(" alice ")

        assertEquals(30_000L, limiter.retryAfterMillis("alice"))
        clock += 10_000L
        assertEquals(20_000L, limiter.retryAfterMillis("alice"))
        clock += 20_000L
        assertNull(limiter.retryAfterMillis("alice"))
    }

    @Test
    fun `success resets failures`() {
        val limiter = LoginAttemptLimiter(
            AppConfig.LoginThrottle(maxFailures = 2, failureWindow = 1.minutes, lockout = 1.minutes),
            now = { 0L },
        )
        limiter.recordFailure("alice")
        limiter.recordSuccess("ALICE ")
        limiter.recordFailure("alice")

        assertNull(limiter.retryAfterMillis("alice"))
    }

    @Test
    fun `failures outside the window do not accumulate`() {
        var clock = 0L
        val limiter = LoginAttemptLimiter(
            AppConfig.LoginThrottle(maxFailures = 2, failureWindow = 1_000.milliseconds, lockout = 1.minutes),
            now = { clock },
        )
        limiter.recordFailure("alice")
        clock += 2_000L
        limiter.recordFailure("alice")

        assertNull(limiter.retryAfterMillis("alice"))
    }

    @Test
    fun `tracked usernames are bounded by LRU eviction`() {
        val limiter = LoginAttemptLimiter(
            AppConfig.LoginThrottle(
                maxFailures = 1,
                failureWindow = 1.minutes,
                lockout = 1.minutes,
                maxTrackedUsernames = 2,
            ),
            now = { 0L },
        )
        limiter.recordFailure("alice")
        limiter.recordFailure("bob")
        limiter.recordFailure("carol")

        assertNull(limiter.retryAfterMillis("alice"))
        assertEquals(60_000L, limiter.retryAfterMillis("bob"))
        assertEquals(60_000L, limiter.retryAfterMillis("carol"))
    }
}
