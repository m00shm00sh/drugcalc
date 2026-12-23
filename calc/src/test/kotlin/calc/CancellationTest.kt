package com.moshy.drugcalc.calc.calc

import com.moshy.drugcalc.calc.datacontroller.Decoder
import com.moshy.drugcalc.calctest.TestCalcLimits
import com.moshy.drugcalc.types.calccommand.*
import com.moshy.drugcalc.types.dataentry.*
import kotlinx.coroutines.*
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Assertions.*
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
    fun `evaluateDecodedCycle checks cancellation`() = runBlocking<Unit> {
        assertThrows<TimeoutCancellationException> {
            withTimeout(5.milliseconds) {
                evaluateDecodedCycle(heavyCycle, config, TestCalcLimits.PERMISSIVE)
            }
        }
    }

    @Test
    fun `reducer checks cancellation`() = runBlocking<Unit> {
        assertThrows<TimeoutCancellationException> {
            withTimeout(5.milliseconds) {
                while (currentCoroutineContext().isActive) {
                    Thread.onSpinWait()
                }
                reducer(listOf(OffsetList(0, listOf(1.0))))
            }
        }
    }

    @Test
    fun `Decoder checks cancellation while expanding ramped cycles`() = runBlocking<Unit> {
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
                duration = 100_000.days,
                freqName = FrequencyName("f1"),
                doseRamp = RampedDose(1.0, FrequencyName("f1")),
            )
        )
        assertThrows<TimeoutCancellationException> {
            withTimeout(5.milliseconds) {
                Decoder(config, data, limits = TestCalcLimits.PERMISSIVE).decode(cycle)
            }
        }
    }

    @Test
    fun `evaluator converts its timeout into CalculationTimeoutException`() = runBlocking {
        val evaluator = Evaluator(
            Evaluator.Config(nThreads = 1, timeout = 5.milliseconds),
            limits = TestCalcLimits.PERMISSIVE,
        )
        val ex = runCatching { evaluator.evaluateCycle(heavyCycle, config) }.exceptionOrNull()
        assertTrue(ex is CalculationTimeoutException, "unexpected exception: $ex")
    }

    @Test
    fun `evaluation stops promptly on caller cancellation`() = runBlocking {
        val evaluator = Evaluator(
            Evaluator.Config(nThreads = 1, timeout = 30.seconds),
            limits = TestCalcLimits.PERMISSIVE,
        )
        val ex = runCatching {
            withTimeout(5.milliseconds) { evaluator.evaluateCycle(heavyCycle, config) }
        }.exceptionOrNull()
        assertTrue(ex is TimeoutCancellationException, "unexpected exception: $ex")
    }
}
