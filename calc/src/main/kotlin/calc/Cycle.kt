package com.moshy.drugcalc.calc.calc

import com.moshy.drugcalc.types.calccommand.*
import com.moshy.drugcalc.types.calccommand.Config as CalcConfig
import com.moshy.drugcalc.types.dataentry.CompoundBase
import com.moshy.containers.circularIterator
import kotlinx.coroutines.*
import kotlin.math.*
import kotlin.time.DurationUnit
import kotlin.time.toDuration

/** Evaluate a cycle of compounds and transformers on the compound results.
 *
 * @param cycle decoded cycle
 * @param config calculator config
 * @see CycleCalculation
 * @see CalcConfig
 * @throws IllegalArgumentException if a transformer is invalid
 */
suspend fun evaluateDecodedCycle(
    cycle: CycleCalculation, config: CalcConfig, limits: CalcLimits = CalcLimits.DEFAULT,
): CycleResult<XYList.OfRaw> {
    validateEvaluationLimits(mapOf(0 to cycle), config, limits)
    val reducedCycles: Map<CompoundBase, List<Double>> =
        evaluateAndReduceCompoundCycles(cycle.compounds, config, limits, prevalidated = true)

    currentCoroutineContext().ensureActive()
    val transformVals: Map<String, List<RangeValue<Double, Int>>> =
        cycle.transformers.associate { transformerCycle ->
            val activeCompound = transformerCycle.compound
            val transformerName = checkNotNull(transformerCycle.transformer)
            val transformerFn = requireNotNull(transformerEntries[transformerName]) {
                // if using DecodedCycle.withRawValues for builder, we can pass in an unvalidated transformer
                "transformer not found: $transformerName"
            }.evaluator
            "$activeCompound:$transformerName" to transformerFn(
                reducedCycles,
                activeCompound,
                transformerCycle.start,
                transformerCycle.duration,
                transformerCycle.freqs
            )
        }

    currentCoroutineContext().ensureActive()
    return CycleResult(
        reducedCycles.entries.associate { (k, v) -> k.value to v.toXYList() } +
            transformVals.mapValues { it.value.toXYList() }
    )

}

/**
 * Using [DecodedCycle] data from [cycles], evaluate each cycle given [Config] then return
 * m: Map<String, List<Double>>, where the key is the active compound name and the value is a list where each index is
 * time past zero and the value at that index is the total dose at that time.
 */
internal suspend fun evaluateAndReduceCompoundCycles(
    cycles: List<DecodedCycle>, config: CalcConfig,
    limits: CalcLimits = CalcLimits.DEFAULT, prevalidated: Boolean = false,
): Map<CompoundBase, List<Double>> {
    currentCoroutineContext().ensureActive()
    if (cycles.isEmpty()) return emptyMap()
    if (!prevalidated) {
        validateEvaluationLimits(mapOf(0 to CycleCalculation(cycles)), config, limits)
    }
    val allCycles: Map<CompoundBase, MutableList<OffsetList<Double>>> =
        buildMap {
            for (decodedCycle in cycles) {
                currentCoroutineContext().ensureActive()
                val correctedDose = correctedDose(decodedCycle, config)
                val cycleVals = compoundCycle(
                        correctedDose,
                        checkNotNull(decodedCycle.halfLife),
                        decodedCycle.duration,
                        decodedCycle.freqs,
                        config.cutoffMilligrams,
                        decodedCycle.tCmax,
                        limits,
                )
                if (cycleVals.isEmpty()) continue
                getOrPut(CompoundBase(decodedCycle.compound)) { mutableListOf() }
                    .add(cycleVals.toOffsetList(decodedCycle.start))
            }
        }

    return allCycles.mapValues { (_, cycles) -> reducer(cycles) }
}

/**
 * Evaluate a cycle of one compound given [dose], [halfLife], [duration], [redosingFrequencies] and generation params.
 *
 * For testing, it is adequate to call [evaluateAndReduceCompoundCycles] with just one cycle having start==0.
 *
 * Returns an empty list when [dose] is at or below cutoff.
 *
 * @param dose dosage, in milligrams; positive
 * @param halfLife compound half life, in time ticks
 * @param duration
 * @param cutoff minimum dose after which to stop evaluating a single administration
 * @param tCmax time to peak concentration, in time ticks; nonnegative
 */
private suspend fun compoundCycle(
    dose: Double, halfLife: Double, duration: Int, redosingFrequencies: List<Int>,
    cutoff: Double, tCmax: Double = 0.0, limits: CalcLimits = CalcLimits.DEFAULT,
): List<Double> {
    if (dose <= cutoff) return emptyList()

    // evaluate exponential decay until the released dose is below the cutoff.
    // validation happens before any large allocation.
    val lastRelease: Int = computeLastReleaseTicks(
        dose = dose,
        halfLife = halfLife,
        cutoff = cutoff,
        tCmax = tCmax,
        maxTicks = limits.maxLastReleaseTicks,
        context = "decoded cycle",
    )
    if (lastRelease <= 0) return emptyList()

    val (administrationCount, lastAdministrationOffset) =
        countAdministrationsAndLastOffset(duration, redosingFrequencies)
    if (lastRelease.toLong() != 0L &&
        administrationCount > limits.maxComputedWork / lastRelease.toLong()
    ) {
        throw CalcLimitException(
            "administration work $administrationCount x $lastRelease exceeds maximum " +
                "${limits.maxComputedWork}"
        )
    }
    val outputLength = lastAdministrationOffset + lastRelease.toLong()
    if (outputLength > limits.maxOutputPoints) {
        throw CalcLimitException(
            "output length $outputLength exceeds maximum ${limits.maxOutputPoints}"
        )
    }
    if (outputLength > Int.MAX_VALUE) {
        throw CalcLimitException("output length $outputLength exceeds Int range")
    }

    // evaluate the values for one iteration and then reference them during shift and sum
    currentCoroutineContext().ensureActive()
    val oneIter = buildList(lastRelease) {
        for (i in 0 until lastRelease) {
            add(release(dose, i, halfLife, tCmax))
        }
    }

    currentCoroutineContext().ensureActive()
    val toReduce = buildList {
        val freqIter = redosingFrequencies.circularIterator()
        var timeAfterStart = 0L
        val durationLong = duration.toLong()
        while (timeAfterStart <= durationLong) {
            add(OffsetList(timeAfterStart.toInt(), oneIter))
            timeAfterStart += freqIter.next().toLong()
        }
    }

    val reduced = reducer(toReduce, outputLength.toInt())
    currentCoroutineContext().ensureActive()
    return reduced
}

/** Evaluate mg_released in mg of a compound given dose, time after administration, and compound info.
 *
 * @param dose dosage, in milligrams; positive
 * @param t time, in time ticks, after administration; nonnegative
 * @param halfLife compound half life, in time ticks
 * @param tCmax time to peak concentration, in time ticks; nonnegative
 * @return mg released [t] time ticks after administration of [dose] mg of compound given [halfLife]
 *   and [tCmax]
 */
private fun release(dose: Double, t: Int, halfLife: Double, tCmax: Double = 0.0): Double {
    val lambda = ln(2.0) / halfLife
    return if (t < tCmax)
        dose * (t / tCmax)
    else
        dose * exp(-(t - tCmax) * lambda)
}