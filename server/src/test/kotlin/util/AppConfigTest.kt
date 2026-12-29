package com.moshy.drugcalc.server.util

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

internal class AppConfigTest {

    @Test
    fun `application config loads all rate limits`() {
        val limits = AppConfig.config(emptyArray()).http.limits
        assertTrue(limits.globalRateLimit.num > 0)
        assertTrue(limits.clientRateLimit.num > 0)
        assertTrue(limits.dataReadRateLimit.num >= limits.maxPageSize)
        assertTrue(limits.globalDataReadRateLimit.num >= limits.maxPageSize)
    }

    @Test
    fun `application config supports data read rate limit overrides`() {
        val limits = AppConfig.config(
            arrayOf(
                "-Dhttp.limits.dataReadRateLimit.num=1500",
                "-Dhttp.limits.dataReadRateLimit.time=2s",
                "-Dhttp.limits.globalDataReadRateLimit.num=20000",
                "-Dhttp.limits.globalDataReadRateLimit.time=3s",
            )
        ).http.limits
        assertEquals(1500, limits.dataReadRateLimit.num)
        assertEquals(2, limits.dataReadRateLimit.time.inWholeSeconds)
        assertEquals(20000, limits.globalDataReadRateLimit.num)
        assertEquals(3, limits.globalDataReadRateLimit.time.inWholeSeconds)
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
