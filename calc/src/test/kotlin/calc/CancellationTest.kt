package com.moshy.drugcalc.calc.calc

import com.moshy.drugcalc.calc.datacontroller.Decoder
import com.moshy.drugcalc.types.calccommand.Config
import com.moshy.drugcalc.types.calccommand.CycleDescription
import com.moshy.drugcalc.types.calccommand.RampedDose
import com.moshy.drugcalc.types.dataentry.*
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal class CancellationTest {
    private val config = Config(tickDuration = 1.days, cutoffMilligrams = 50.0)

    private val heavyCycle = CycleCalculation(
        compounds = listOf(
            DecodedCycle(
                compound = "foo",
                dose = 100.0,
                halfLife = 1.0,
                start = 0,
                duration = 2_000_000,
                freqs = listOf(1),
            )
        )
    )

    @Test
    fun `evaluateDecodedCycle checks cancellation`() {
        var checks = 0
        assertThrows<CancellationException> {
            evaluateDecodedCycle(heavyCycle, config) {
                if (++checks > 5) throw CancellationException("stop")
            }
        }
        assertTrue(checks > 0)
    }

    @Test
    fun `reducer checks cancellation`() {
        var checks = 0
        assertThrows<CancellationException> {
            reducer(
                listOf(OffsetList(0, List(100_000) { 1.0 })),
                checkCancelled = { if (++checks > 2) throw CancellationException("stop") },
            )
        }
        assertTrue(checks > 0)
    }

    @Test
    fun `Decoder checks cancellation while expanding ramped cycles`() {
        val data = Data(
            compounds = mapOf(
                CompoundName("foo") to CompoundInfo(1.days),
            ),
            frequencies = mapOf(
                FrequencyName("f1") to FrequencyValue(listOf(1.days)),
            ),
        )
        val cycle = listOf(
            CycleDescription(
                compoundOrBlend = "foo",
                dose = 100.0,
                start = 0.days,
                duration = 100.days,
                freqName = FrequencyName("f1"),
                doseRamp = RampedDose(1.0, FrequencyName("f1")),
            )
        )
        var checks = 0
        assertThrows<CancellationException> {
            Decoder(config, data).decode(cycle) {
                if (++checks > 5) throw CancellationException("stop")
            }
        }
        assertTrue(checks > 0)
    }

    @Test
    fun `evaluator converts its timeout into CalculationTimeoutException`() = runBlocking {
        val evaluator = Evaluator(Evaluator.Config(nThreads = 1, timeout = 5.milliseconds))
        val ex = runCatching { evaluator.evaluateCycle(heavyCycle, config) }.exceptionOrNull()
        assertTrue(ex is CalculationTimeoutException, "unexpected exception: $ex")
    }

    @Test
    fun `evaluation stops promptly on caller cancellation`() = runBlocking {
        val evaluator = Evaluator(Evaluator.Config(nThreads = 1, timeout = 30.seconds))
        val ex = runCatching {
            withTimeout(5.milliseconds) { evaluator.evaluateCycle(heavyCycle, config) }
        }.exceptionOrNull()
        assertTrue(ex is TimeoutCancellationException, "unexpected exception: $ex")
    }
}
