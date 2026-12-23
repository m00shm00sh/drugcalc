package com.moshy.drugcalc.calc.calc

import com.moshy.drugcalc.calc.datacontroller.Decoder
import com.moshy.drugcalc.types.calccommand.*
import com.moshy.drugcalc.types.dataentry.*
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

internal class CalcLimitsTest {
    private val limits = CalcLimits.DEFAULT
    private val dayTick = Config(tickDuration = 1.days, cutoffMilligrams = 0.01)
    private val minuteTick = Config(tickDuration = 1.minutes, cutoffMilligrams = 0.01)

    private val testCompound = CompoundName(CompoundBase("test"))
    private val daily = FrequencyName("daily")
    private val baseData = mapOf(
        testCompound to CompoundInfo(halfLife = 1.days),
    )
    private val dailyFreq = mapOf(daily to FrequencyValue(listOf(1.days)))

    private fun cycle(
        compound: String = "test", dose: Double = 100.0,
        duration: kotlin.time.Duration = 1.days, freq: String = "daily",
        start: kotlin.time.Duration = 0.days, ramp: RampedDose? = null,
    ) = CycleDescription(
        compoundOrBlend = compound,
        dose = dose,
        start = start,
        duration = duration,
        freqName = FrequencyName(freq),
        doseRamp = ramp,
    )

    private suspend fun decode(
        cycle: List<CycleDescription>, data: Data,
        config: Config = dayTick, calcLimits: CalcLimits = limits,
    ) = Decoder(config, data, limits = calcLimits).decode(cycle)

    @Test
    fun `config tick and cutoff ranges are enforced`() {
        val cases = listOf(
            Config(tickDuration = 1.milliseconds, cutoffMilligrams = 0.01),
            Config(tickDuration = 31.days, cutoffMilligrams = 0.01),
            Config(tickDuration = 1.days, cutoffMilligrams = 1e-9),
            Config(tickDuration = 1.days, cutoffMilligrams = 2e4),
        )
        for (config in cases) {
            assertThrows<CalcLimitException> { validateConfigLimits(config, limits) }
        }
        assertDoesNotThrow { validateConfigLimits(dayTick, limits) }
    }

    @Test
    fun `cycle entry count is bounded`() {
        val req = CycleRequest(
            cycle = List(limits.maxCycleEntries + 1) {
                cycle(duration = 1.days)
            }
        )
        val ex = assertThrows<CalcLimitException> {
            validateCycleRequestLimits(req, dayTick, limits)
        }
        assert(ex.message!!.contains("entry count"))
    }

    @Test
    fun `cycle timeline, dose and ramp addDose are bounded`() {
        val tooLong = CycleRequest(listOf(cycle(duration = (limits.maxTimelineTicks + 1).days)))
        assertThrows<CalcLimitException> {
            validateCycleRequestLimits(tooLong, dayTick, limits)
        }
        val startPlusDuration = CycleRequest(
            listOf(cycle(start = 100.days, duration = (limits.maxTimelineTicks - 99).days))
        )
        assertThrows<CalcLimitException> {
            validateCycleRequestLimits(startPlusDuration, dayTick, limits)
        }
        val tooHighDose = CycleRequest(listOf(cycle(dose = limits.maxAdminDoseMilligrams + 1.0)))
        assertThrows<CalcLimitException> {
            validateCycleRequestLimits(tooHighDose, dayTick, limits)
        }
        val tooLargeRampStep = CycleRequest(
            listOf(cycle(ramp = RampedDose(limits.maxAdminDoseMilligrams + 1.0, daily)))
        )
        assertThrows<CalcLimitException> {
            validateCycleRequestLimits(tooLargeRampStep, dayTick, limits)
        }
    }

    @Test
    fun `tiny tickDuration and cutoff are rejected before decoding`() = runTest {
        val data = Data(compounds = baseData, frequencies = dailyFreq)
        assertThrows<CalcLimitException> {
            decode(
                listOf(cycle(duration = 1.days)),
                data,
                config = Config(tickDuration = 1.milliseconds, cutoffMilligrams = 0.01),
            )
        }
        assertThrows<CalcLimitException> {
            decode(
                listOf(cycle(duration = 1.days)),
                data,
                config = Config(tickDuration = 1.days, cutoffMilligrams = 1e-9),
            )
        }
    }

    @Test
    fun `oversized duration and tCmax are rejected`() = runTest {
        val dailyData = Data(compounds = baseData, frequencies = dailyFreq)
        assertThrows<CalcLimitException> {
            decode(
                listOf(cycle(duration = (limits.maxTimelineTicks + 1).days)),
                dailyData,
            )
        }
        // tCmax exceeds tick cap while staying under wall-clock cap.
        val tcData = Data(
            compounds = mapOf(
                testCompound to CompoundInfo(halfLife = 1.days, tCmax = 100.days)
            ),
            frequencies = dailyFreq,
        )
        assertThrows<CalcLimitException> {
            decode(
                listOf(cycle(duration = 1.days)),
                tcData,
                config = Config(tickDuration = 1.hours, cutoffMilligrams = 0.01),
            )
        }
        // tCmax exceeds wall-clock cap at coarse tick.
        val tcWallData = Data(
            compounds = mapOf(
                testCompound to CompoundInfo(halfLife = 1.days, tCmax = 301.days)
            ),
            frequencies = dailyFreq,
        )
        assertThrows<CalcLimitException> {
            decode(
                listOf(cycle(duration = 1.days)),
                tcWallData.copy(
                    frequencies = mapOf(daily to FrequencyValue(listOf(24.hours)))
                ),
                config = Config(tickDuration = 1.days, cutoffMilligrams = 0.01),
            )
        }
    }

    @Test
    fun `frequency list size is bounded`() = runTest {
        val bigFreq = FrequencyName("big")
        val data = Data(
            compounds = baseData,
            frequencies = mapOf(
                bigFreq to FrequencyValue(
                    List(limits.maxFrequencyValues + 1) { 1.days }
                )
            ),
        )
        val ex = assertThrows<CalcLimitException> {
            decode(listOf(cycle(freq = "big")), data)
        }
        assert(ex.message!!.contains("frequency"))
    }

    @Test
    fun `decoded frequency list limit permits ramp-generated groups`() = runTest {
        val minuteFreq = FrequencyName("minute")
        val data = Data(
            compounds = mapOf(
                testCompound to CompoundInfo(halfLife = 1.minutes)
            ),
            frequencies = mapOf(
                minuteFreq to FrequencyValue(listOf(1.minutes)),
            ),
        )
        val cycle = CycleDescription(
            compoundOrBlend = "test",
            dose = 10.0,
            start = 0.minutes,
            duration = 100.minutes,
            freqName = minuteFreq,
            doseRamp = RampedDose(1.0, minuteFreq),
        )
        decode(listOf(cycle), data, config = minuteTick)
    }

    @Test
    fun `ramp administrations are bounded before group allocation`() = runTest {
        val minuteFreq = FrequencyName("minute")
        val onceFreq = FrequencyName("once")
        val data = Data(
            compounds = mapOf(
                testCompound to CompoundInfo(halfLife = 1.days)
            ),
            frequencies = mapOf(
                minuteFreq to FrequencyValue(listOf(1.minutes)),
                onceFreq to FrequencyValue(listOf(limits.maxTimelineTicks.minutes)),
            ),
        )
        val cycle = CycleDescription(
            compoundOrBlend = "test",
            dose = 10.0,
            start = 0.minutes,
            duration = limits.maxTimelineTicks.minutes,
            freqName = minuteFreq,
            doseRamp = RampedDose(1.0, onceFreq),
        )
        val ex = assertThrows<CalcLimitException> {
            decode(listOf(cycle), data, config = minuteTick)
        }
        assert(ex.message!!.contains("ramp administrations"))
    }

    @Test
    fun `decoded cycle count is bounded for ramps`() = runTest {
        val minuteFreq = FrequencyName("minute")
        val data = Data(
            compounds = mapOf(
                testCompound to CompoundInfo(halfLife = 1.minutes)
            ),
            frequencies = mapOf(
                minuteFreq to FrequencyValue(listOf(1.minutes)),
            ),
        )
        val cycle = CycleDescription(
            compoundOrBlend = "test",
            dose = 10.0,
            start = 0.minutes,
            duration = 600.minutes,
            freqName = minuteFreq,
            doseRamp = RampedDose(1.0, minuteFreq),
        )
        val ex = assertThrows<CalcLimitException> {
            decode(listOf(cycle), data, config = minuteTick)
        }
        assert(ex.message!!.contains("decoded cycle"))
    }

    @Test
    fun `decoded cycle count is bounded for blend expansion`() = runTest {
        val expansionLimits = limits.copy(maxBlendComponents = 1_000_000)
        val count = limits.maxDecodedCycles + 1
        val compounds = (0 until count).associate { index ->
            CompoundName(CompoundBase("c$index")) to CompoundInfo(halfLife = 1.days)
        }
        val blend = BlendValue(
            (0 until count).associate { index ->
                CompoundName(CompoundBase("c$index")) to 1.0
            }
        )
        val data = Data(
            compounds = compounds,
            blends = mapOf(BlendName("huge") to blend),
            frequencies = dailyFreq,
        )
        val cycle = CycleDescription(
            prefix = CycleDescription.PREFIX_BLEND,
            compoundOrBlend = "huge",
            dose = 100.0,
            start = 0.days,
            duration = 1.days,
            freqName = daily,
        )
        val ex = assertThrows<CalcLimitException> {
            decode(listOf(cycle), data, calcLimits = expansionLimits)
        }
        assert(ex.message!!.contains("expansion") || ex.message!!.contains("decoded cycle"))
    }

    @Test
    fun `blend component count is bounded`() = runTest {
        val compounds = (0..limits.maxBlendComponents).associate { index ->
            CompoundName(CompoundBase("c$index")) to CompoundInfo(halfLife = 1.days)
        }
        val blend = BlendValue(
            (0..limits.maxBlendComponents).associate { index ->
                CompoundName(CompoundBase("c$index")) to 1.0
            }
        )
        val data = Data(
            compounds = compounds,
            blends = mapOf(BlendName("huge") to blend),
            frequencies = dailyFreq,
        )
        val cycle = CycleDescription(
            prefix = CycleDescription.PREFIX_BLEND,
            compoundOrBlend = "huge",
            dose = 100.0,
            start = 0.days,
            duration = 1.days,
            freqName = daily,
        )
        val ex = assertThrows<CalcLimitException> {
            decode(listOf(cycle), data)
        }
        assert(ex.message!!.contains("blend") && ex.message!!.contains("components"))
    }

    @Test
    fun `halfLife and effective tail envelope are enforced`() = runTest {
        val longHalfLife = Data(
            compounds = mapOf(testCompound to CompoundInfo(halfLife = 31.days)),
            frequencies = dailyFreq,
        )
        assertThrows<CalcLimitException> {
            decode(listOf(cycle()), longHalfLife)
        }

        // 30d half-life: ~10.1mg fits in the 300d tight tail wall at cutoff 0.01.
        val maxHalfLifeData = Data(
            compounds = mapOf(testCompound to CompoundInfo(halfLife = 30.days)),
            frequencies = dailyFreq,
        )
        decode(listOf(cycle(dose = 10.0)), maxHalfLifeData)
        assertThrows<CalcLimitException> {
            decode(listOf(cycle(dose = 11.0)), maxHalfLifeData)
        }
    }

    @Test
    fun `generous dose cap applies while long half-life still shrinks effective dose`() = runTest {
        val shortHalfLife = Data(
            compounds = mapOf(testCompound to CompoundInfo(halfLife = 1.days)),
            frequencies = dailyFreq,
        )
        decode(listOf(cycle(dose = limits.maxAdminDoseMilligrams)), shortHalfLife)
        assertThrows<CalcLimitException> {
            decode(listOf(cycle(dose = limits.maxAdminDoseMilligrams + 1.0)), shortHalfLife)
        }
        // Same generous dose with a 30d half-life creates a >300d tail and is rejected.
        val longHalfLife = Data(
            compounds = mapOf(testCompound to CompoundInfo(halfLife = 30.days)),
            frequencies = dailyFreq,
        )
        assertThrows<CalcLimitException> {
            decode(listOf(cycle(dose = limits.maxAdminDoseMilligrams)), longHalfLife)
        }
    }

    @Test
    fun `lastRelease tick cap boundary`() {
        fun decoded(halfLife: Double) = DecodedCycle(
            compound = "test",
            dose = 100.0,
            halfLife = halfLife,
            start = 0,
            duration = 1,
            freqs = listOf(1),
        )
        assertDoesNotThrow {
            validateDecodedCycleStructure(decoded(602.0), minuteTick, limits, "test")
        }
        assertThrows<CalcLimitException> {
            validateDecodedCycleStructure(decoded(603.0), minuteTick, limits, "test")
        }
    }

    @Test
    fun `total output points are bounded across compounds`() = runTest {
        val compounds = (0 until 11).map { index ->
            DecodedCycle(
                compound = "c$index",
                dose = 10.0,
                halfLife = 1.0,
                start = 0,
                duration = limits.maxTimelineTicks,
                freqs = listOf(1),
            )
        }
        val ex = assertThrows<CalcLimitException> {
            validateEvaluationLimits(
                mapOf(0 to CycleCalculation(compounds)),
                dayTick,
                limits,
            )
        }
        assert(ex.message!!.contains("output points"))
    }

    @Test
    fun `total computed work is bounded`() = runTest {
        // 6401 daily (minute-tick) administrations × 8000-tick tail exceeds 16M work.
        val compound = DecodedCycle(
            compound = "test",
            dose = 100.0,
            halfLife = 602.0,
            start = 0,
            duration = limits.maxTimelineTicks,
            freqs = listOf(1),
        )
        val ex = assertThrows<CalcLimitException> {
            validateEvaluationLimits(
                mapOf(0 to CycleCalculation(listOf(compound))),
                minuteTick,
                limits,
            )
        }
        assert(ex.message!!.contains("work"))
    }
}
