package com.moshy.drugcalc.server.http

import com.moshy.ProxyMap
import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO_ALL
import com.moshy.drugcalc.server.http.util.postJson
import com.moshy.drugcalc.server.http.util.withServer
import com.moshy.drugcalc.types.calccommand.*
import com.moshy.drugcalc.types.dataentry.*
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit
import kotlin.time.toDuration

internal class CalcLimitsEndpointsTest {
    private fun cycle(
        compound: String = "anavar", dose: Double = 100.0,
        duration: kotlin.time.Duration = 3.days, freq: String = "every day",
        group: Int = 0, ramp: RampedDose? = null,
    ) = CycleDescription(
        compoundOrBlend = compound,
        dose = dose,
        start = 0.toDuration(DurationUnit.DAYS),
        duration = duration,
        freqName = FrequencyName(freq),
        group = group,
        doseRamp = ramp,
    )

    private suspend fun io.ktor.client.HttpClient.assertRejected(req: CycleRequest, expect: String? = null) {
        val response = postJson("/api/calc") { setBody(req) }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        val body = response.bodyAsText()
        if (expect != null) assertTrue(body.contains(expect), "body did not contain '$expect': $body")
    }

    @Test
    fun `calc limit endpoints return 400 and valid boundary returns 200`() = withServer(RO_ALL) {
        configDurationDoseEntryCountLimits()
        frequencyTCmaxAndHalfLifeLimits()
        decodedCycleAndOutputCaps()
    }

    private suspend fun io.ktor.client.HttpClient.configDurationDoseEntryCountLimits() {
        assertRejected(
            CycleRequest(cycle = listOf(cycle(duration = 401.days)), config = null),
            "exceeds maximum"
        )
        assertRejected(
            CycleRequest(
                cycle = listOf(cycle()),
                config = ProxyMap<Config>("tickDuration" to 1.milliseconds),
            ),
            "tickDuration"
        )
        assertRejected(
            CycleRequest(
                cycle = listOf(cycle()),
                config = ProxyMap<Config>("cutoffMilligrams" to 1e-9),
            ),
            "cutoffMilligrams"
        )
        assertRejected(CycleRequest(cycle = listOf(cycle(dose = 10_001.0))), "dose")
        assertRejected(
            CycleRequest(cycle = List(129) { cycle() }),
            "entry count"
        )
    }

    private suspend fun io.ktor.client.HttpClient.frequencyTCmaxAndHalfLifeLimits() {
        val dayTick = ProxyMap<Config>("tickDuration" to 1.days)
        val largeTCmax = Data(
            compounds = mapOf(
                CompoundName(CompoundBase("test")) to CompoundInfo(halfLife = 1.days, tCmax = 400.days)
            ),
        )
        assertRejected(
            CycleRequest(
                cycle = listOf(cycle(compound = "test", duration = 1.days)),
                data = largeTCmax,
                config = dayTick,
            ),
            "tCmax"
        )
        val largeFrequency = Data(
            frequencies = mapOf(
                FrequencyName("huge") to FrequencyValue(List(17) { 1.days })
            )
        )
        assertRejected(
            CycleRequest(
                cycle = listOf(cycle(compound = "anavar", duration = 1.days, freq = "huge")),
                data = largeFrequency,
                config = dayTick,
            ),
            "frequency"
        )
        val longHalfLife = Data(
            compounds = mapOf(
                CompoundName(CompoundBase("test")) to CompoundInfo(halfLife = 31.days)
            )
        )
        assertRejected(
            CycleRequest(
                cycle = listOf(cycle(compound = "test", duration = 1.days)),
                data = longHalfLife,
                config = dayTick,
            ),
            "halfLife"
        )
        val longTail = Data(
            compounds = mapOf(
                CompoundName(CompoundBase("test")) to CompoundInfo(halfLife = 30.days)
            )
        )
        assertRejected(
            CycleRequest(
                cycle = listOf(cycle(compound = "test", duration = 1.days)),
                data = longTail,
                config = dayTick,
            ),
            "effective tail"
        )
    }

    private suspend fun io.ktor.client.HttpClient.decodedCycleAndOutputCaps() {
        val dayTick = ProxyMap<Config>("tickDuration" to 1.days)
        assertRejected(
            CycleRequest(
                cycle = listOf(
                    cycle(
                        duration = 600.days,
                        ramp = RampedDose(1.0, FrequencyName("every day")),
                    )
                ),
                config = dayTick,
            ),
            "decoded cycle"
        )
        // 10 distinct groups × ~6.5k computed output cells exceeds the 64k output cap.
        assertRejected(
            CycleRequest(
                cycle = List(10) { group ->
                    cycle(duration = 400.days, group = group)
                }
            ),
            "output points"
        )

        val oneYear = CycleRequest(cycle = listOf(cycle(duration = 365.days)))
        postJson("/api/calc") { setBody(oneYear) }.apply {
            assertEquals(HttpStatusCode.OK, status)
        }
    }
}
