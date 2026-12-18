package com.moshy.drugcalc.calc.calc

import com.moshy.drugcalc.types.calccommand.*
import com.moshy.drugcalc.types.dataentry.CompoundBase
import com.moshy.drugcalc.commontest.*
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.*
import kotlin.math.exp
import kotlin.math.ln
import kotlin.test.assertNotNull
import kotlin.time.*

private val ONE_DAY = 1.toDuration(DurationUnit.DAYS)
private val DAY = 2
private val config = Config(ONE_DAY / 2, 0.01, false)


internal class CycleTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("testArgsForEvaluateDecodedCycle")
    fun testEvaluateDecodedCycle(name: String, a: CheckArg<DecodedCycleResult, CycleCalculation>) =
        runTest { a.invokeSuspend { evaluateDecodedCycle(this, config) } }

    @ParameterizedTest(name = "{0}")
    @MethodSource("testArgsForEvaluateAndReduceCompoundCycles")
    fun testEvaluateAndReduceCompoundCycles(name: String, a: CheckArg<CycleResult, EvaluateAndReduceCompoundCyclesP>) =
        runTest {
            a.invokeSuspend { evaluateAndReduceCompoundCycles(cycle, config).mapKeys { (k, _) -> k.value } }
        }

    @Test
    fun `compoundCycle with tCmax rises linearly then decays from the peak`() = runTest {
        val cfg = Config(ONE_DAY, 0.01, false)
        val data = evaluateAndReduceCompoundCycles(
            listOf(DecodedCycle("foo", 100.0, 2.0, 0, 10, listOf(100), tCmax = 2.0)),
            cfg
        ).getValue(CompoundBase("foo"))
        val lambda = ln(2.0) / 2.0
        assertAll(
            { assertEquals(0.0, data[0], "zero at administration") },
            { assertEquals(50.0, data[1], "halfway up the linear rise") },
            { assertEquals(100.0, data[2], "peak at tCmax") },
            { assertEquals(100.0 * exp(-lambda), data[3], "decay starts at tCmax") },
            { assertEquals(50.0, data[4], "one half-life after tCmax") }
        )
    }

    @Test
    fun `compoundCycle with fractional tCmax samples the continuous curve`() = runTest {
        val cfg = Config(ONE_DAY, 0.01, false)
        val data = evaluateAndReduceCompoundCycles(
            listOf(DecodedCycle("foo", 100.0, 2.0, 0, 10, listOf(100), tCmax = 1.5)),
            cfg
        ).getValue(CompoundBase("foo"))
        val lambda = ln(2.0) / 2.0
        assertAll(
            { assertEquals(0.0, data[0]) },
            { assertEquals(100.0 * (1.0 / 1.5), data[1]) },
            { assertEquals(100.0 * exp(-0.5 * lambda), data[2]) }
        )
    }

    @Test
    fun `compoundCycle with tCmax extends the decay tail`() = runTest {
        val cfg = Config(ONE_DAY, 10.0, false)
        suspend fun cycleVals(tCmax: Double) =
            evaluateAndReduceCompoundCycles(
                listOf(DecodedCycle("foo", 100.0, 1.0, 0, 1, listOf(100), tCmax = tCmax)),
                cfg
            ).getValue(CompoundBase("foo"))
        val immediate = cycleVals(0.0)
        val delayed = cycleVals(3.0)
        assertAll(
            { assertEquals(4, immediate.size) },
            { assertEquals(12.5, immediate[3], 1e-9) },
            { assertEquals(7, delayed.size) },
            { assertEquals(12.5, delayed[6], 1e-9) }
        )
    }

    @Test
    fun `compoundCycle with tCmax and dose at cutoff is empty`() = runTest {
        val cfg = Config(ONE_DAY, 0.01, false)
        val data = evaluateAndReduceCompoundCycles(
            listOf(DecodedCycle("foo", cfg.cutoffMilligrams, 2.0, 0, 10, listOf(10), tCmax = 2.0)),
            cfg
        )
        assertTrue(data.isEmpty())
    }

    @Test
    fun `compoundCycle with tCmax overlaps redoses by superposition`() = runTest {
        val cfg = Config(ONE_DAY, 0.01, false)
        val data = evaluateAndReduceCompoundCycles(
            listOf(DecodedCycle("foo", 100.0, 2.0, 0, 2, listOf(2), tCmax = 2.0)),
            cfg
        ).getValue(CompoundBase("foo"))
        val lambda = ln(2.0) / 2.0
        assertAll(
            { assertEquals(0.0, data[0]) },
            { assertEquals(50.0, data[1]) },
            { assertEquals(100.0, data[2]) },
            { assertEquals(100.0 * exp(-lambda) + 50.0, data[3]) }
        )
    }


    internal companion object {

        @JvmStatic
        fun testArgsForEvaluateDecodedCycle() =
            listOf(
                arrayOf(
                    "compound + transformer",
                    CheckArg.nothrow<DecodedCycleResult, _>(
                        CycleCalculation(
                            listOf(
                                DecodedCycle(
                                    "foo", 75.0, DAY * 2.0,
                                    0, DAY * 7,
                                    listOf(DAY)
                                )
                            ),
                            listOf(
                                DecodedCycle(
                                    "foo",
                                    start = DAY, duration = DAY * 6,
                                    freqs = listOf(DAY * 2),
                                    transformer = "median"
                                )
                            )
                        )
                    ) { result ->
                        assertAll({
                            assertTrue(
                                result["foo"]!!
                                    .x
                                    .zipWithNext()
                                    .all { (a, b) ->
                                        (b - a) == 1
                                    },
                                "decodeCompound"
                            )
                        }, {
                            assertTrue(
                                result["foo:median"]!!
                                    .x
                                    .zipWithNext()
                                    .all { (a, b) ->
                                        (b - a) == DAY * 2
                                    }, "decodeTransformer"
                            )
                        })
                    }
                ),
                arrayOf(
                    "1x2 compound + transformer",
                    CheckArg.nothrow<DecodedCycleResult, _>(
                        CycleCalculation(
                            compounds = listOf(
                                DecodedCycle(
                                    "foo", dose = 100.0, halfLife = 2.0,
                                    start = 0, duration = 7, freqs = listOf(1)
                                ),
                            ),
                            transformers = listOf(
                                DecodedCycle(
                                    "foo", start = 0, duration = 7, freqs = listOf(1),
                                    transformer = "median"
                                )
                            )
                        )
                    ) {
                        assertAll(
                            // check that the compounds and transformers entries didn't overwrite each other
                            { assertEquals(setOf("foo", "foo:median"), it.keys) },
                            { assertEquals(XYList.PlotType.POINT, it["foo"]!!.plotType) },
                            { assertEquals(XYList.PlotType.BAR, it["foo:median"]!!.plotType) }
                        )
                    }
                ),
                arrayOf(
                    "compound below cutoff",
                    CheckArg.nothrow<DecodedCycleResult, _>(
                        CycleCalculation(
                            listOf(
                                DecodedCycle(
                                    "foo",
                                    dose = config.cutoffMilligrams / 2,
                                    halfLife = durationToTicksF(ONE_DAY, config.tickDuration),
                                    start = 0,
                                    duration = durationToTicks(ONE_DAY * 7, config.tickDuration),
                                    freqs = durationToTicks(
                                        listOf(ONE_DAY * 2),
                                        config.tickDuration
                                    )
                                )
                            )
                        )
                    ) { assertTrue(it.isEmpty()) }
                ),
                arrayOf(
                    "missing transformer",
                    CheckArg.throws<IllegalArgumentException, _>(
                        CycleCalculation(
                            // we need a dummy compound because empty list is an automatically invalid CycleCalculation
                            compounds = listOf(DecodedCycle("foo", 1.0, 1.0, 0, 1, listOf(1))),
                            transformers = listOf(
                                DecodedCycle(
                                    "foo", start = 0, duration = 7, freqs = listOf(1),
                                    transformer = "fred"
                                )
                            )
                        ), "transformer not found: fred"
                    )
                ),
                arrayOf(
                    "transformer not evaluated",
                    CheckArg.throws<IllegalArgumentException, _>(
                        CycleCalculation(
                            // we need a dummy compound because empty list is an automatically invalid CycleCalculation
                            compounds = listOf(DecodedCycle("bar", 1.0, 1.0, 0, 1, listOf(1))),
                            transformers = listOf(
                                DecodedCycle(
                                    "foo", start = 0, duration = 7, freqs = listOf(1),
                                    transformer = "median"
                                )
                            )
                        ), "compound <foo> not evaluated prior to transformer <median>"
                    )
                ),
                arrayOf(
                    "transformer out of range",
                    CheckArg.throws<IllegalArgumentException, _>(
                        CycleCalculation(
                            compounds = listOf(
                                DecodedCycle(
                                    "foo", dose = 100.0, halfLife = 1.0,
                                    start = 0, duration = 1, freqs = listOf(1)
                                ),
                            ),
                            transformers = listOf(
                                DecodedCycle(
                                    "foo",
                                    start = 100,
                                    duration = 7,
                                    freqs = listOf(1),
                                    transformer = "median"
                                )
                            )
                        ), "the transformer foo:median is invalid because there is no data for it to transform"
                    )
                )
            )
                .map { Arguments.of(*it) }

        class EvaluateAndReduceCompoundCyclesP(
            val cycle: List<DecodedCycle>,
            val config: Config
        )

        @JvmStatic
        fun testArgsForEvaluateAndReduceCompoundCycles() =
            listOf(
                // [0] = name: String, [1] = a: CheckArg<CycleResult>
                arrayOf(
                    "compoundCycle(1) !lambdaDoseCorrection",
                    CheckArg.nothrow<CycleResult, _>(
                        EvaluateAndReduceCompoundCyclesP(
                            listOf(
                                DecodedCycle(
                                    "foo",
                                    100.0,
                                    durationToTicksF(ONE_DAY, config.tickDuration),
                                    2 /* 1d */,
                                    durationToTicks(ONE_DAY * 7, config.tickDuration),
                                    durationToTicks(listOf(ONE_DAY * 2), config.tickDuration)
                                )
                            ),
                            config
                        )
                    ) {
                        assertEquals(1, it.size)
                        val /* @TimeTickIndexed */ data = assertNotNull(it["foo"])
                        assertAll(
                            { assertEquals(0.0, data[0], "start") },
                            { assertEquals(0.0, data[1], "start") },
                            { assertEquals(data[2], data[4] * 2, "one half life") },
                            { assertEquals(100.0, data[2], "original dose") },
                            { assertGreater(greaterThan = data[2], data[6], "shift and reduce") },
                            { assertLess(lessThan = data[14], data[18], "last redose") },
                            { assertTrue(data.last() >= 0.01) } // cutoff
                        )
                    }
                ),
                arrayOf(
                    "compoundCycle(1) lambdaDoseCorrection",
                    CheckArg.nothrow<CycleResult, _>(
                        EvaluateAndReduceCompoundCyclesP(
                            listOf(
                                DecodedCycle(
                                    // for halfLife, we need a number != ONE_DAY to verify scaling
                                    "foo", 100.0, durationToTicksF(
                                        ONE_DAY * 2,
                                        config.tickDuration
                                    ),
                                    0, durationToTicks(ONE_DAY * 7, config.tickDuration),
                                    durationToTicks(listOf(ONE_DAY * 2), config.tickDuration)
                                )
                            ),
                            config.copy(doLambdaDoseCorrection = true)
                        )
                    ) {
                        assertEquals(1, it.size)
                        assertLess(100.0, it["foo"]?.get(0), "original dose / lambda")
                    }
                ),
                arrayOf(
                    "compoundCycle(1x2)",
                    CheckArg.nothrow<CycleResult, _>(
                        EvaluateAndReduceCompoundCyclesP(
                            listOf(
                                DecodedCycle(
                                    "foo",
                                    100.0,
                                    durationToTicksF(ONE_DAY, config.tickDuration),
                                    0 /* 0 */,
                                    durationToTicks(ONE_DAY * 7, config.tickDuration),
                                    durationToTicks(listOf(ONE_DAY * 2), config.tickDuration)
                                ),
                                DecodedCycle(
                                    "foo",
                                    100.0,
                                    durationToTicksF(ONE_DAY, config.tickDuration),
                                    4 /* 1d */,
                                    durationToTicks(ONE_DAY * 7, config.tickDuration),
                                    durationToTicks(listOf(ONE_DAY * 2), config.tickDuration)
                                )
                            ), config
                        )
                    ) {
                        assertEquals(1, it.size)
                        val /* @TimeTickIndexed */ data = assertNotNull(it["foo"])
                        assertAll(
                            { assertGreater(200.0, data[4], ">0 redoses + original dose") },
                            { assertGreater(0.001, data.last(), "cutoff") }
                        )
                    }
                ),
                arrayOf(
                    "compoundCycle(2x1)",
                    CheckArg.nothrow<CycleResult, _>(
                        EvaluateAndReduceCompoundCyclesP(
                            listOf(
                                DecodedCycle(
                                    "foo",
                                    100.0,
                                    durationToTicksF(ONE_DAY, config.tickDuration),
                                    0 /* 1d */,
                                    durationToTicks(ONE_DAY * 7, config.tickDuration),
                                    durationToTicks(listOf(ONE_DAY * 2), config.tickDuration)
                                ),
                                DecodedCycle(
                                    "bar",
                                    100.0,
                                    durationToTicksF(ONE_DAY, config.tickDuration),
                                    4 /* dd */,
                                    durationToTicks(ONE_DAY * 7, config.tickDuration),
                                    durationToTicks(listOf(ONE_DAY * 2), config.tickDuration)
                                )
                            ), config
                        )
                    ) {
                        assertEquals(setOf("foo", "bar"), it.keys)
                        assertAll(
                            "cycle of two compounds",
                            { assertEquals(100.0, it["foo"]!![0]) },
                            { assertLess(200.0, it["foo"]!![4]) },
                            { assertEquals(100.0, it["bar"]!![4]) }
                        )
                    }
                ),
                arrayOf(
                    "compoundCycle(dose == cutoff)",
                    CheckArg.nothrow<CycleResult, _>(
                        EvaluateAndReduceCompoundCyclesP(
                            listOf(
                                DecodedCycle(
                                    "foo",
                                    config.cutoffMilligrams,
                                    durationToTicksF(ONE_DAY, config.tickDuration),
                                    0,
                                    durationToTicks(ONE_DAY * 7, config.tickDuration),
                                    durationToTicks(listOf(ONE_DAY * 2), config.tickDuration)
                                )
                            ),
                            config
                        )
                    ) {
                        assertTrue(it.isEmpty())
                    }
                ),
                arrayOf(
                    "compoundCycle(dose < cutoff)",
                    CheckArg.nothrow<CycleResult, _>(
                        EvaluateAndReduceCompoundCyclesP(
                            listOf(
                                DecodedCycle(
                                    "foo",
                                    config.cutoffMilligrams / 2,
                                    durationToTicksF(ONE_DAY, config.tickDuration),
                                    0,
                                    durationToTicks(ONE_DAY * 7, config.tickDuration),
                                    durationToTicks(listOf(ONE_DAY * 2), config.tickDuration)
                                )
                            ),
                            config
                        )
                    ) {
                        assertTrue(it.isEmpty())
                    }
                ),
                arrayOf(
                    "compoundCycle(0)",
                    CheckArg.nothrow<CycleResult, _>(
                        EvaluateAndReduceCompoundCyclesP(emptyList(), config)
                    ) {
                        assertTrue(it.isEmpty())
                    }
                )
            )
                .map { Arguments.of(*it) }

    }
}

private fun durationToTicksF(d: Duration, tick: Duration): Double = d / tick
private fun durationToTicks(d: Duration, tick: Duration): Int = (d / tick).toInt()
private fun durationToTicks(ds: List<Duration>, tick: Duration): List<Int> =
    ds.map { (it / tick).toInt() }

private typealias CycleResult = Map<String, List<Double>>
private typealias DecodedCycleResult = Map<String, XYList.OfRaw>
