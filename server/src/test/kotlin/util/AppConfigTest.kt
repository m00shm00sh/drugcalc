package com.moshy.drugcalc.server.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class AppConfigTest {

    @Test
    fun `application config loads both rate limits`() {
        val limits = AppConfig.config(emptyArray()).http.limits
        assertTrue(limits.globalRateLimit.num > 0)
        assertTrue(limits.clientRateLimit.num > 0)
    }

    @Test
    fun `application config loads metrics defaults`() {
        val metrics = AppConfig.config(emptyArray()).metrics
        assertTrue(metrics.enabled)
        assertTrue("127.0.0.1" in metrics.ipWhitelist)
        assertTrue("::1" in metrics.ipWhitelist)
    }

    @Test
    fun `metrics config supports overrides`() {
        val metrics = AppConfig.config(
            arrayOf(
                "-Dmetrics.enabled=false",
                "-Dmetrics.ipWhitelist=127.0.0.1,10.0.0.0/8",
            )
        ).metrics
        assertFalse(metrics.enabled)
        assertEquals(listOf("127.0.0.1", "10.0.0.0/8"), metrics.ipWhitelist)
    }
}
