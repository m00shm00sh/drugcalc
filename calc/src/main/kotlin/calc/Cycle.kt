package com.moshy.drugcalc.calc.calc

import com.moshy.drugcalc.types.calccommand.*
import com.moshy.drugcalc.types.calccommand.Config as CalcConfig
import com.moshy.drugcalc.types.dataentry.CompoundBase
import com.moshy.containers.circularIterator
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
fun evaluateDecodedCycle(
    cycle: CycleCalculation,
    config: CalcConfig,
    checkCancelled: () -> Unit = {},
): CycleResult<XYList.OfRaw> {
    val reducedCycles: Map<CompoundBase, List<Double>> =
        evaluateAndReduceCompoundCycles(cycle.compounds, config, checkCancelled)

    val transformVals: Map<String, List<RangeValue<Double, Int>>> =
        cycle.transformers.associate { transformerCycle ->
            checkCancelled()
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
                transformerCycle.freqs,
                checkCancelled,
            )
        }

    checkCancelled()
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
internal fun evaluateAndReduceCompoundCycles(
    cycles: List<DecodedCycle>,
    config: CalcConfig,
    checkCancelled: () -> Unit = {},
): Map<CompoundBase, List<Double>> {
    val allCycles: Map<CompoundBase, MutableList<OffsetList<Double>>> =
        buildMap {
            for (decodedCycle in cycles) {
                checkCancelled()
                val dose = checkNotNull(decodedCycle.dose)
                val halfLife = checkNotNull(decodedCycle.halfLife)
                val correctedDose =
                    if (config.doLambdaDoseCorrection) {
                        /* The original formula with the lambda correction of dose scales halfLife to days instead of
                         * tickDurations. Rescale halfLife from @TimeTickScaled to days to reproduce "traditional"
                         * behavior.
                         */
                        val lambda = ln(2.0) /
                                (halfLife * (config.tickDuration / (1).toDuration(DurationUnit.DAYS)))
                        dose * min(lambda, 1.0)
                    } else
                        dose
                val cycleVals = compoundCycle(
                        correctedDose, halfLife, decodedCycle.duration, decodedCycle.freqs,
                        config.cutoffMilligrams, decodedCycle.tCmax, checkCancelled)
                if (cycleVals.isEmpty()) continue
                getOrPut(CompoundBase(decodedCycle.compound)) { mutableListOf() }
                    .add(cycleVals.toOffsetList(decodedCycle.start))
            }
        }

    return allCycles.mapValues { (_, cycles) -> reducer(cycles, checkCancelled = checkCancelled) }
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
private fun compoundCycle(
    dose: Double,
    halfLife: Double,
    duration: Int,
    redosingFrequencies: List<Int>,
    cutoff: Double,
    tCmax: Double = 0.0,
    checkCancelled: () -> Unit = {},
): List<Double> {
    if (dose <= cutoff) return emptyList()
    checkCancelled()

    // evaluate exponential decay until the released dose is below the cutoff
    val lastRelease: Int = ceil(tCmax + releaseInv(dose, cutoff, halfLife)).toInt()

    if (lastRelease <= 0) return emptyList()

    // evaluate the values for one iteration and then reference them during shift and sum
    val oneIter = buildList(lastRelease) {
        for (i in 0 until lastRelease) {
            if (i and 1023 == 0) checkCancelled()
            add(release(dose, i, halfLife, tCmax))
        }
    }

    val toReduce = buildList {
        val freqIter = redosingFrequencies.circularIterator()
        var timeAfterStart = 0
        while (timeAfterStart <= duration) {
            checkCancelled()
            add(OffsetList(timeAfterStart, oneIter))
            timeAfterStart += freqIter.next()
        }
    }

    return reducer(toReduce, toReduce.last().offset + lastRelease, checkCancelled)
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

/** Calculate inverse of release for `t` parameter.
 *
 * Let R(t) = release(dose, t, compound).
 * This function will solve for some t = R_inv(release) such that R(R_inv(release)) == release.
 *
 * @param dose dosage, in milligrams; positive
 * @param mgReleased dosage released at `t` to be found, in milligrams; positive
 * @param halfLife compound half life, in time ticks
 * @return time in time ticks after administration such that active dose is [mgReleased]
 */
private fun releaseInv(dose: Double, mgReleased: Double, halfLife: Double): Double {
    val lambda: Double = ln(2.0) / halfLife
    return ln(mgReleased / dose) / -lambda
}