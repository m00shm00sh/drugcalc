package com.moshy.drugcalc.cmdclient.handlers

import com.moshy.drugcalc.cmdclient.io.BulkPushStop
import com.moshy.drugcalc.cmdclient.io.BulkRetryPolicy
import com.moshy.drugcalc.cmdclient.io.RateLimitedException
import com.moshy.drugcalc.types.dataentry.*
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal class DataBulkPushTest {
    private val compound = CompoundName("foo") to CompoundInfo(1.seconds)
    private val blend = BlendName("mix") to BlendValue(
        mapOf(
            CompoundName("foo") to 1.0,
            CompoundName("bar") to 2.0,
        )
    )
    private val frequency = FrequencyName("f1") to FrequencyValue(listOf(1.seconds))

    @Test
    fun `pushes frequencies compounds then blends before clearing data`() = runTest {
        val calls = mutableListOf<String>()
        val data = Data(
            compounds = mapOf(compound),
            blends = mapOf(blend),
            frequencies = mapOf(frequency),
        )

        val result = pushDataWithRetry(
            data,
            BulkRetryPolicy(jitterMillis = 0),
            sendCompounds = { calls.add("compounds:${it.size}") },
            sendBlends = { calls.add("blends:${it.size}") },
            sendFrequencies = { calls.add("frequencies:${it.size}") },
        )

        assertEquals(listOf("frequencies:1", "compounds:1", "blends:1"), calls)
        assertEquals(3, result.applied)
        assertTrue(result.remaining.compounds.isEmpty())
        assertTrue(result.remaining.blends.isEmpty())
        assertTrue(result.remaining.frequencies.isEmpty())
        assertNull(result.stop)
    }

    @Test
    fun `compound abort retains compounds and blends but removes committed frequencies`() = runTest {
        val calls = mutableListOf<String>()
        val data = Data(
            compounds = mapOf(compound),
            blends = mapOf(blend),
            frequencies = mapOf(frequency),
        )
        val waits = mutableListOf<Duration>()

        val result = pushDataWithRetry(
            data,
            BulkRetryPolicy(maxConsecutiveNoProgress = 1, jitterMillis = 0),
            sleep = { waits.add(it) },
            sendCompounds = {
                calls.add("compounds:${it.size}")
                throw RateLimitedException(1.seconds, 1, 0, "")
            },
            sendBlends = { calls.add("blends:${it.size}") },
            sendFrequencies = { calls.add("frequencies:${it.size}") },
        )

        assertEquals(listOf("frequencies:1", "compounds:1"), calls)
        assertEquals(1, result.applied)
        assertTrue(result.remaining.frequencies.isEmpty())
        assertEquals(setOf(compound.first), result.remaining.compounds.keys)
        assertEquals(setOf(blend.first), result.remaining.blends.keys)
        assertTrue(result.stop is BulkPushStop.RateLimited)
    }

    @Test
    fun `partial compound chunk success keeps remaining compounds and all blends`() = runTest {
        val c1 = CompoundName("a") to CompoundInfo(1.seconds)
        val c2 = CompoundName("b") to CompoundInfo(2.seconds)
        val data = Data(
            compounds = linkedMapOf(c1, c2),
            blends = mapOf(blend),
        )
        val waits = mutableListOf<Duration>()
        val sent = mutableListOf<Set<CompoundName>>()

        val result = pushDataWithRetry(
            data,
            BulkRetryPolicy(maxConsecutiveNoProgress = 2, jitterMillis = 0),
            sleep = { waits.add(it) },
            sendCompounds = { chunk ->
                sent.add(chunk.keys)
                when {
                    chunk.size > 1 ->
                        throw RateLimitedException(null, 1, 0, "")
                    CompoundName("b") in chunk ->
                        throw RateLimitedException(1.seconds, 1, 0, "")
                }
            },
            sendBlends = { fail("blends must not be sent before compounds complete") },
            sendFrequencies = { fail("no frequencies pending") },
        )

        assertEquals(
            listOf(
                setOf(CompoundName("a"), CompoundName("b")),
                setOf(CompoundName("a")),
                setOf(CompoundName("b")),
                setOf(CompoundName("b")),
            ),
            sent,
        )
        assertEquals(listOf(1.seconds), waits)
        assertEquals(1, result.applied)
        assertEquals(setOf(CompoundName("b")), result.remaining.compounds.keys)
        assertEquals(setOf(blend.first), result.remaining.blends.keys)
        assertTrue(result.stop is BulkPushStop.RateLimited)
    }
}
