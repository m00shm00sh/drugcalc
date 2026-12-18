package com.moshy.drugcalc.common.metrics

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class MetricsSupportTest {
    @Test
    fun `meters are cached per registry and tags`() {
        val registry = SimpleMeterRegistry()
        val otherRegistry = SimpleMeterRegistry()

        val timer = timerFor(registry, "test.timer", arrayOf("k", "v"), "success")
        assertSame(timer, timerFor(registry, "test.timer", arrayOf("k", "v"), "success"))
        assertNotSame(timer, timerFor(registry, "test.timer", arrayOf("k", "v"), "error"))
        assertNotSame(timer, timerFor(otherRegistry, "test.timer", arrayOf("k", "v"), "success"))

        val counter = counterFor(registry, "test.counter", arrayOf("k", "v"))
        assertSame(counter, counterFor(registry, "test.counter", arrayOf("k", "v")))
        assertNotSame(counter, counterFor(otherRegistry, "test.counter", arrayOf("k", "v")))
    }

    @Test
    fun `counter helpers preserve names tags and amounts`() {
        val registry = SimpleMeterRegistry()
        registry.incrementCounter("test.counter", "k", "v")
        registry.incrementCounter("test.counter", "k", "v")
        registry.addCounter("test.counter", 2.5, "k", "v")

        val counter = registry.get("test.counter").tags("k", "v").counter()
        assertEquals(4.5, counter.count())
    }

    @Test
    fun `recordDuration records success and error outcomes`() = runBlocking {
        val registry = SimpleMeterRegistry()

        val result = registry.recordDuration("test.duration", "op", "x") { 42 }
        assertEquals(42, result)
        runCatching {
            registry.recordDuration<Unit>("test.duration", "op", "x") {
                throw IllegalStateException("boom")
            }
        }

        val successTimer = registry.get("test.duration")
            .tags("op", "x", "outcome", "success")
            .timer()
        val errorTimer = registry.get("test.duration")
            .tags("op", "x", "outcome", "error")
            .timer()
        assertEquals(1, successTimer.count())
        assertEquals(1, errorTimer.count())
        assertTrue(successTimer.totalTime(java.util.concurrent.TimeUnit.NANOSECONDS) >= 0)
    }

    @Test
    fun `null registry still runs blocks and ignores counters`() = runBlocking {
        val registry: MeterRegistry? = null
        registry.incrementCounter("test.counter", "k", "v")
        registry.addCounter("test.counter", 1.0, "k", "v")
        val result = registry.recordDuration("test.duration", "op", "x") { "ok" }
        assertEquals("ok", result)
    }
}
