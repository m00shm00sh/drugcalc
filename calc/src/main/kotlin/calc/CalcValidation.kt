package com.moshy.drugcalc.calc.calc

import com.moshy.drugcalc.types.calccommand.CalcLimits
import com.moshy.drugcalc.types.calccommand.Config
import com.moshy.drugcalc.types.calccommand.CycleDescription
import com.moshy.drugcalc.types.calccommand.CycleRequest
import com.moshy.drugcalc.types.dataentry.CompoundName
import com.moshy.drugcalc.types.dataentry.Data
import com.moshy.drugcalc.types.dataentry.FrequencyName
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs
import kotlin.math.absoluteValue
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.min
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.toDuration

/** Thrown when a calculation request exceeds the configured [CalcLimits]. */
class CalcLimitException(message: String) : IllegalArgumentException(message)

private fun failLimit(message: () -> String): Nothing = throw CalcLimitException(message())

/** Validate the effective calculator config against [limits]. */
fun validateConfigLimits(config: Config, limits: CalcLimits) {
    if (!config.tickDuration.isFinite() ||
        config.tickDuration < limits.minTickDuration ||
        config.tickDuration > limits.maxTickDuration
    ) {
        failLimit {
            "tickDuration ${config.tickDuration} must be within " +
                "${limits.minTickDuration}..${limits.maxTickDuration}"
        }
    }
    if (!config.cutoffMilligrams.isFinite() ||
        config.cutoffMilligrams < limits.minCutoffMilligrams ||
        config.cutoffMilligrams > limits.maxCutoffMilligrams
    ) {
        failLimit {
            "cutoffMilligrams ${config.cutoffMilligrams} must be within " +
                "${limits.minCutoffMilligrams}..${limits.maxCutoffMilligrams}"
        }
    }
}

/**
 * Convert a duration to an exact tick count, enforcing that it is a finite multiple of
 * [tickDuration] within `Int` range.
 */
internal fun transcodeDurationTicks(duration: Duration, tickDuration: Duration, context: String): Int {
    val contextStr by lazy { "$context=$duration" }
    require(duration.isFinite()) { "$contextStr is not finite" }
    require(tickDuration.isFinite() && tickDuration.isPositive()) {
        "invalid tickDuration=$tickDuration"
    }
    val div = duration / tickDuration
    require(div.isFinite()) { "$contextStr out of range for Int" }
    require(kotlin.math.floor(div) == kotlin.math.ceil(div)) {
        "$contextStr not compatible with tickDuration=$tickDuration"
    }
    require(div.absoluteValue < Int.MAX_VALUE.toDouble()) {
        "$contextStr out of range for Int"
    }
    return div.toInt()
}

internal fun validateTimelineTicks(startTicks: Int, durationTicks: Int, limits: CalcLimits, context: String) {
    if (startTicks < 0) failLimit { "$context start must be nonnegative" }
    if (durationTicks <= 0) failLimit { "$context duration must be positive" }
    if (startTicks > limits.maxTimelineTicks) {
        failLimit { "$context start ($startTicks ticks) exceeds maximum ${limits.maxTimelineTicks} ticks" }
    }
    if (durationTicks > limits.maxTimelineTicks) {
        failLimit { "$context duration ($durationTicks ticks) exceeds maximum ${limits.maxTimelineTicks} ticks" }
    }
    val end = startTicks.toLong() + durationTicks.toLong()
    if (end > limits.maxTimelineTicks.toLong()) {
        failLimit {
            "$context end ($end ticks) exceeds maximum timeline of ${limits.maxTimelineTicks} ticks"
        }
    }
}

/** Validate the request entries independently of resolved names and config merging. */
internal fun validateCycleEntries(cycle: List<CycleDescription>, config: Config, limits: CalcLimits) {
    if (cycle.size > limits.maxCycleEntries) {
        failLimit {
            "cycle entry count ${cycle.size} exceeds maximum ${limits.maxCycleEntries}"
        }
    }
    cycle.forEachIndexed { index, entry ->
        val context = "cycle[$index]"
        val startTicks = transcodeDurationTicks(entry.start, config.tickDuration, "$context.start")
        val durationTicks = transcodeDurationTicks(entry.duration, config.tickDuration, "$context.duration")
        validateTimelineTicks(startTicks, durationTicks, limits, context)

        if (entry.prefix != CycleDescription.PREFIX_TRANSFORMER) {
            val dose = entry.dose
            if (dose == null || !dose.isFinite() || dose <= 0.0 || dose > limits.maxAdminDoseMilligrams) {
                failLimit {
                    "$context dose ${dose ?: "null"} mg must be finite, positive and at most " +
                        "${limits.maxAdminDoseMilligrams} mg"
                }
            }
        }
        entry.doseRamp?.let { ramp ->
            val add = ramp.addDose
            if (!add.isFinite() || add == 0.0 || abs(add) > limits.maxAdminDoseMilligrams) {
                failLimit {
                    "$context doseRamp.addDose $add must be finite, non-zero and within " +
                        "±${limits.maxAdminDoseMilligrams} mg"
                }
            }
        }
    }
}

/**
 * Validate request-level limits that can be checked before resolving names.
 *
 * Name-dependent checks (resolved half-lives, tCmax, frequency lists) happen in the decoder.
 */
fun validateCycleRequestLimits(req: CycleRequest, config: Config, limits: CalcLimits) {
    validateConfigLimits(config, limits)
    validateCycleEntries(req.cycle, config, limits)
    req.data?.let { validateResolvedDataLimits(it, limits) }
}

/** Validate resolved data entries that affect calculation cost and the dose/tail envelope. */
internal fun validateResolvedDataLimits(data: Data, limits: CalcLimits) {
    for ((name, info) in data.compounds) {
        if (!info.halfLife.isFinite() || !info.halfLife.isPositive() ||
            info.halfLife > limits.maxHalfLife
        ) {
            failLimit {
                "compound $name halfLife ${info.halfLife} must be finite, positive and at most " +
                    "${limits.maxHalfLife}"
            }
        }
        if (!info.tCmax.isFinite() || info.tCmax.isNegative() ||
            info.tCmax > limits.maxEffectiveTailWall
        ) {
            failLimit {
                "compound $name tCmax ${info.tCmax} must be finite, nonnegative and at most " +
                    "${limits.maxEffectiveTailWall}"
            }
        }
    }
    for ((name, blend) in data.blends) {
        if (blend.size > limits.maxBlendComponents) {
            failLimit {
                "blend $name has ${blend.size} components, exceeding maximum ${limits.maxBlendComponents}"
            }
        }
    }
    for ((name, freq) in data.frequencies) {
        if (freq.size > limits.maxFrequencyValues) {
            failLimit {
                "frequency $name has ${freq.size} values, exceeding maximum ${limits.maxFrequencyValues}"
            }
        }
        freq.forEachIndexed { index, value ->
            if (!value.isFinite() || !value.isPositive()) {
                failLimit {
                    "frequency $name value[$index] must be finite and positive"
                }
            }
        }
    }
}

/** `t * halfLife / ln(2)` in ticks; the positive root of the exponential decay to cutoff. */
internal fun releaseInvTicks(dose: Double, cutoff: Double, halfLife: Double): Double =
    ln(dose / cutoff) * halfLife / ln(2.0)

/** Compute clamped `lastRelease` ticks, rejecting non-finite or excessive tails before allocation. */
internal fun computeLastReleaseTicks(
    dose: Double, halfLife: Double, cutoff: Double,
    tCmax: Double, maxTicks: Int, context: String,
): Int {
    if (dose <= cutoff) return 0
    val raw = tCmax + releaseInvTicks(dose, cutoff, halfLife)
    if (!raw.isFinite() || raw > maxTicks.toDouble()) {
        failLimit { "$context lastRelease $raw ticks exceeds maximum $maxTicks ticks" }
    }
    if (raw <= 0.0) return 0
    val rounded = ceil(raw).toInt()
    if (rounded > maxTicks) {
        failLimit { "$context lastRelease $rounded ticks exceeds maximum $maxTicks ticks" }
    }
    return rounded
}

/**
 * Validate one decoded cycle's field ranges, timeline, frequency list, dose/half-life caps and
 * effective wall-clock tail. Returns `lastRelease` ticks for compound cycles, or `0` for
 * transformers / doses at or below cutoff.
 */
internal fun validateDecodedCycleStructure(
    decoded: DecodedCycle, config: Config, limits: CalcLimits, context: String,
): Int {
    if (decoded.start < 0) failLimit { "$context start ${decoded.start} is negative" }
    if (decoded.duration <= 0) failLimit { "$context duration ${decoded.duration} is nonpositive" }
    if (decoded.start > limits.maxTimelineTicks || decoded.duration > limits.maxTimelineTicks) {
        failLimit {
            "$context start=${decoded.start}, duration=${decoded.duration} exceeds maximum " +
                "${limits.maxTimelineTicks} ticks"
        }
    }
    // A single-administration ramp group is represented as start=t, duration=1; allow one
    // synthetic tick beyond the request's [start, start + duration] envelope.
    val end = decoded.start.toLong() + decoded.duration.toLong()
    if (end > limits.maxTimelineTicks.toLong() + 1L) {
        failLimit {
            "$context end=$end ticks exceeds maximum timeline of ${limits.maxTimelineTicks} ticks"
        }
    }
    if (!decoded.tCmax.isFinite() || decoded.tCmax < 0.0 ||
        decoded.tCmax > limits.maxTCmaxTicks.toDouble()
    ) {
        failLimit {
            "$context tCmax=${decoded.tCmax} ticks must be finite, nonnegative and at most " +
                "${limits.maxTCmaxTicks} ticks"
        }
    }
    if (decoded.freqs.isEmpty()) failLimit { "$context freqs must not be empty" }
    val maxDecodedFreqs = maxOf(limits.maxFrequencyValues, limits.maxRampAdministrations)
    if (decoded.freqs.size > maxDecodedFreqs) {
        failLimit {
            "$context frequency list size ${decoded.freqs.size} exceeds maximum $maxDecodedFreqs"
        }
    }
    decoded.freqs.forEachIndexed { index, ticks ->
        if (ticks <= 0) failLimit { "$context freqs[$index] must be positive" }
        if (ticks > limits.maxTimelineTicks) {
            failLimit {
                "$context freqs[$index] ($ticks ticks) exceeds maximum ${limits.maxTimelineTicks} ticks"
            }
        }
    }

    if (!decoded.transformer.isNullOrEmpty()) return 0

    val dose = decoded.dose
    val halfLife = decoded.halfLife
    if (dose == null || halfLife == null) {
        failLimit { "$context compound cycle is missing dose or halfLife" }
    }
    if (!dose.isFinite() || dose <= 0.0) {
        failLimit { "$context dose $dose must be finite and positive" }
    }
    if (dose > limits.maxAdminDoseMilligrams) {
        failLimit {
            "$context dose $dose mg exceeds maximum ${limits.maxAdminDoseMilligrams} mg"
        }
    }
    if (!halfLife.isFinite() || halfLife <= 0.0) {
        failLimit { "$context halfLife $halfLife ticks must be finite and positive" }
    }
    val maxHalfLifeTicks = limits.maxHalfLife / config.tickDuration
    if (halfLife > maxHalfLifeTicks) {
        failLimit {
            "$context halfLife $halfLife ticks exceeds maximum ${limits.maxHalfLife} " +
                "($maxHalfLifeTicks ticks at tickDuration=${config.tickDuration})"
        }
    }
    val maxTailTicks = limits.maxEffectiveTailWall / config.tickDuration
    val tailTicks =
        if (dose <= config.cutoffMilligrams)
            decoded.tCmax
        else
            decoded.tCmax + releaseInvTicks(dose, config.cutoffMilligrams, halfLife)
    if (!tailTicks.isFinite() || tailTicks > maxTailTicks) {
        failLimit {
            "$context effective tail $tailTicks ticks exceeds maximum " +
                "${limits.maxEffectiveTailWall} ($maxTailTicks ticks at tickDuration=${config.tickDuration})"
        }
    }
    return computeLastReleaseTicks(
        dose = dose,
        halfLife = halfLife,
        cutoff = config.cutoffMilligrams,
        tCmax = decoded.tCmax,
        maxTicks = limits.maxLastReleaseTicks,
        context = context,
    )
}

internal fun correctedDose(decoded: DecodedCycle, config: Config): Double {
    val dose = checkNotNull(decoded.dose)
    val halfLife = checkNotNull(decoded.halfLife)
    return if (config.doLambdaDoseCorrection) {
        val lambda = ln(2.0) /
            (halfLife * (config.tickDuration / (1).toDuration(DurationUnit.DAYS)))
        dose * min(lambda, 1.0)
    } else {
        dose
    }
}

/**
 * Count circular-frequency administrations whose offset is `<= duration` and return the last
 * offset. Computed in O(freqs.size), without iterating or allocating the administrations.
 */
internal fun countAdministrationsAndLastOffset(duration: Int, freqs: List<Int>): Pair<Long, Long> {
    if (freqs.isEmpty()) throw CalcLimitException("frequency list must not be empty")
    var period = 0L
    for ((index, value) in freqs.withIndex()) {
        if (value <= 0) throw CalcLimitException("freqs[$index] must be positive")
        period = satAdd(period, value.toLong())
    }
    val total = duration.toLong()
    val fullPeriods = total / period
    val n = freqs.size.toLong()
    var count = satAdd(1L, satMul(fullPeriods, n))
    val base = satMul(fullPeriods, period)

    var prefix = 0L
    var extra = 0L
    for (value in freqs) {
        prefix = satAdd(prefix, value.toLong())
        val at = satAdd(base, prefix)
        if (at <= total) {
            count = satAdd(count, 1L)
            extra = prefix
        } else {
            break
        }
    }
    val lastOffset = if (extra > 0L) satAdd(base, extra) else base
    return count to lastOffset
}

internal data class EvaluationCost(val work: Long, val outputPoints: Long)

private fun satAdd(a: Long, b: Long): Long =
    if (b > 0L && a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b

private fun satMul(a: Long, b: Long): Long {
    if (a == 0L || b == 0L) return 0L
    if (a > 0L && b > 0L && a > Long.MAX_VALUE / b) return Long.MAX_VALUE
    return a * b
}

private fun estimateCompoundCost(
    decoded: DecodedCycle, config: Config, limits: CalcLimits, context: String,
): Pair<EvaluationCost, Long> {
    if (!decoded.transformer.isNullOrEmpty()) {
        failLimit { "$context transformer entry is not a compound cycle" }
    }
    validateDecodedCycleStructure(decoded, config, limits, context)
    val corrected = correctedDose(decoded, config)
    if (corrected <= config.cutoffMilligrams || !corrected.isFinite()) {
        return EvaluationCost(0L, 0L) to 0L
    }
    val halfLife = checkNotNull(decoded.halfLife)
    val lastRelease = computeLastReleaseTicks(
        dose = corrected,
        halfLife = halfLife,
        cutoff = config.cutoffMilligrams,
        tCmax = decoded.tCmax,
        maxTicks = limits.maxLastReleaseTicks,
        context = context,
    )
    if (lastRelease == 0) return EvaluationCost(0L, 0L) to 0L
    val (administrations, lastAdminOffset) =
        countAdministrationsAndLastOffset(decoded.duration, decoded.freqs)
    val innerWork = satMul(administrations, lastRelease.toLong())
    val relativeOutput = satAdd(lastAdminOffset, lastRelease.toLong())
    // Reduction loop plus oneIter allocation/length and admin-list overhead.
    val work = satAdd(
        satAdd(innerWork, lastRelease.toLong()),
        satAdd(administrations, relativeOutput),
    )
    val absoluteOutput = satAdd(decoded.start.toLong(), relativeOutput)
    return EvaluationCost(work, relativeOutput) to absoluteOutput
}

private fun estimateTransformerCost(
    decoded: DecodedCycle, config: Config, limits: CalcLimits, context: String,
): EvaluationCost {
    if (decoded.transformer.isNullOrEmpty()) {
        failLimit { "$context non-transformer entry is in transformer cycle list" }
    }
    validateDecodedCycleStructure(decoded, config, limits, context)
    val (blocks, _) = countAdministrationsAndLastOffset(decoded.duration, decoded.freqs)
    val maxFreq = decoded.freqs.maxOf { it }.toLong()
    // Block loop plus scanning block windows; conservative upper-bound estimate.
    val work = satAdd(
        satAdd(decoded.duration.toLong(), maxFreq),
        satMul(blocks, 2L),
    )
    return EvaluationCost(work, blocks)
}

/**
 * Estimate total compound/transformer work and output cells for [cycles] and reject before
 * evaluation allocates reduction/output lists.
 */
internal suspend fun validateEvaluationLimits(
    cycles: Map<Int, CycleCalculation>, config: Config, limits: CalcLimits,
) {
    validateConfigLimits(config, limits)
    var totalWork = 0L
    var totalOutput = 0L
    for ((group, calculation) in cycles) {
        currentCoroutineContext().ensureActive()
        val compoundOutput = mutableMapOf<String, Long>()
        calculation.compounds.forEachIndexed { index, decoded ->
            currentCoroutineContext().ensureActive()
            val context = "group[$group] compound[$index] ${decoded.compound}"
            val (cost, absoluteOutput) = estimateCompoundCost(decoded, config, limits, context)
            totalWork = satAdd(totalWork, cost.work)
            val prev = compoundOutput[decoded.compound] ?: 0L
            compoundOutput[decoded.compound] = maxOf(prev, absoluteOutput)
        }
        // Outer reducer allocation/loop cost.
        for (length in compoundOutput.values) {
            totalWork = satAdd(totalWork, length)
            totalOutput = satAdd(totalOutput, length)
        }
        calculation.transformers.forEachIndexed { index, decoded ->
            currentCoroutineContext().ensureActive()
            val context = "group[$group] transformer[$index] ${decoded.transformer}"
            val cost = estimateTransformerCost(decoded, config, limits, context)
            totalWork = satAdd(totalWork, cost.work)
            totalOutput = satAdd(totalOutput, cost.outputPoints)
        }
        if (totalWork > limits.maxComputedWork) {
            failLimit {
                "computed work estimate $totalWork exceeds maximum ${limits.maxComputedWork}"
            }
        }
        if (totalOutput > limits.maxOutputPoints) {
            failLimit {
                "total output points $totalOutput exceeds maximum ${limits.maxOutputPoints}"
            }
        }
    }
}
