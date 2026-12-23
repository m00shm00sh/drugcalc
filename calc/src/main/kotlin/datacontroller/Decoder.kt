package com.moshy.drugcalc.calc.datacontroller

import com.moshy.containers.circularIterator
import com.moshy.drugcalc.calc.calc.*
import com.moshy.drugcalc.types.calccommand.*
import com.moshy.drugcalc.types.dataentry.*
import kotlinx.coroutines.*
import kotlin.collections.iterator
import kotlin.math.*
import kotlin.time.Duration

/**
 * Decodes a symbolic cycle given [config], [names], and [transformerFreqs] into something
 * [evaluateDecodedCycle] can work with.
 */
class Decoder(
    private val config: Config, private val names: Data,
    /** frequency names reserved for transformers, like "." for every time tick. */
    transformerFreqs: Map<FrequencyName, FrequencyValue> = emptyMap(),
    private val limits: CalcLimits = CalcLimits.DEFAULT,
) {
    private val tickDuration = config.tickDuration
    private val cutoffMilligrams = config.cutoffMilligrams

    private val transformerFreqs = generateTransformerFreqs(config) +
            transformerFreqs.mapKeys { (k, _) -> k.clean() }

    private class DecodeBudget(private val limits: CalcLimits) {
        var decodedCycles: Int = 0
            private set
        var rampAdministrations: Int = 0
            private set

        fun claimDecoded(context: String) {
            if (decodedCycles >= limits.maxDecodedCycles) {
                throw CalcLimitException(
                    "$context: decoded cycle count exceeds maximum ${limits.maxDecodedCycles}"
                )
            }
            ++decodedCycles
        }

        fun claimRampAdministration(context: String) {
            if (rampAdministrations >= limits.maxRampAdministrations) {
                throw CalcLimitException(
                    "$context: ramp administrations exceed maximum ${limits.maxRampAdministrations}"
                )
            }
            ++rampAdministrations
        }
    }

    /** Decode [cycle] into a map of group id to [CycleCalculation].
     * Each [CycleDescription] is routed to the list for its [CycleDescription.group] value
     * (defaulting to 0) and decoded independently. Negative sentinel groups are resolved first:
     * [CycleDescription.GROUP_AUTO_NEW] becomes the next group in the sequence starting from 1
     * not yet claimed by a preceding entry, and [CycleDescription.GROUP_COPY_PREVIOUS] copies the
     * group of the preceding entry.
     * @throws IllegalArgumentException if a copy-previous group has no preceding entry or
     *   request/data limits are exceeded
     * @throw IllegalStateException on name resulution because invalid [names] was supplied
     */
    suspend fun decode(cycle: List<CycleDescription>): Map<Int, CycleCalculation> {
        currentCoroutineContext().ensureActive()
        validateConfigLimits(config, limits)
        validateResolvedDataLimits(names, limits)
        validateCycleEntries(cycle, config, limits)
        val budget = DecodeBudget(limits)
        val resolvedGroups = resolveGroups(
            cycle.map { UnresolvedGroup(it.prefix, it.group) }
        )
        return cycle.zip(resolvedGroups)
            .groupBy { (_, group) -> group }
            .mapValues { (_, entries) ->
                decodeGroup(entries.map { (description, _) -> description }, budget)
            }
    }

    private suspend fun decodeGroup(cycle: List<CycleDescription>, budget: DecodeBudget): CycleCalculation {
        currentCoroutineContext().ensureActive()
        val transformerCycles: MutableList<CycleDescription> = mutableListOf()

        // pass 1: expand blends and resolve names
        val expandedCycles = buildList {
            var expandedCount = 0
            for (compoundOrTransformer in cycle) {
                val name = compoundOrTransformer.compoundOrBlend
                val variant = compoundOrTransformer.variantOrTransformer
                when (compoundOrTransformer.prefix) {
                    CycleDescription.PREFIX_TRANSFORMER -> {
                        transformerCycles.add(compoundOrTransformer)
                    }

                    CycleDescription.PREFIX_BLEND -> {
                        val bn = BlendName(name).clean()
                        val entry = names.blends[bn]
                        checkNotNull(entry) {
                            "unresolved blend $bn"
                        }
                        // Check expansion count before summing/allocating component runs.
                        if (entry.size > limits.maxDecodedCycles - expandedCount) {
                            throw CalcLimitException(
                                "blend $bn expansion exceeds maximum decoded cycles " +
                                    "${limits.maxDecodedCycles}"
                            )
                        }
                        expandedCount += entry.size
                        // BlendValue components are positive and nonempty; sum after the count cap.
                        val blendSum = entry.values.sum()
                        for ((cName, cDose) in entry) {
                            check(cName in names.compounds) {
                                "the blend $name contains an unresolved compound $cName"
                            }
                            val scale = cDose / blendSum
                            val doseRamp = compoundOrTransformer.doseRamp?.let {
                                RampedDose(it.addDose * scale, it.addFreqName)
                            }
                            add(
                                CycleDescriptionWithValidatedName(
                                    cName,
                                    compoundOrTransformer.dose!! * scale,
                                    doseRamp,
                                    compoundOrTransformer
                                )
                            )
                        }
                    }

                    CycleDescription.PREFIX_COMPOUND -> {
                        if (expandedCount >= limits.maxDecodedCycles) {
                            throw CalcLimitException(
                                "decoded cycle count exceeds maximum ${limits.maxDecodedCycles}"
                            )
                        }
                        ++expandedCount
                        val cn = CompoundName(CompoundBase(name), variant).clean()
                        check(cn in names.compounds) {
                            "unresolved compound $cn"
                        }
                        add(
                            CycleDescriptionWithValidatedName(
                                cn,
                                compoundOrTransformer.dose!!,
                                compoundOrTransformer.doseRamp,
                                compoundOrTransformer
                            )
                        )
                    }
                }
            }
        }

        currentCoroutineContext().ensureActive()
        // pass 2: decode compounds
        val decodedCycles = buildList {
            for (expandedCycle in expandedCycles) {
                currentCoroutineContext().ensureActive()
                val cName = expandedCycle.compoundName
                // if this throws, some expansion transformation let an unvalidated compound name slip by
                val cInfo = checkNotNull(names.compounds[cName]) {
                    "unresolved compound $cName"
                }
                if (expandedCycle.doseRamp == null) {
                    val fVals = resolveFrequency(expandedCycle.freqName)
                    val transcoded = transcodeTimes(
                        expandedCycle.start,
                        expandedCycle.duration,
                        fVals
                    )
                    val decoded = DecodedCycle(
                        compound = cName.compound.value,
                        dose = expandedCycle.dose * cInfo.pctActive,
                        halfLife = cInfo.halfLife / tickDuration,
                        start = transcoded.start,
                        duration = transcoded.duration,
                        freqs = transcoded.freqs,
                        tCmax = cInfo.tCmax / tickDuration
                    )
                    validateDecodedCycleStructure(
                        decoded, config, limits,
                        "compound ${cName.compound.value} (${cName.variant})"
                    )
                    budget.claimDecoded("compound ${cName.compound.value}")
                    add(decoded)
                } else {
                    addAll(
                        decodeRampedCycle(
                            cName,
                            expandedCycle.dose,
                            expandedCycle.start,
                            expandedCycle.duration,
                            expandedCycle.freqName,
                            expandedCycle.doseRamp,
                            cInfo,
                            budget,
                        )
                    )
                }
            }
        }

        require(decodedCycles.isNotEmpty()) {
            "cycle doesn't have any compounds"
        }

        currentCoroutineContext().ensureActive()
        // pass 3: decode transformers
        val decodedTransformerCycles = buildList {
            for (transformerCycle in transformerCycles) {
                currentCoroutineContext().ensureActive()
                // the strings were untouched in the compounds & blends pass so clean now
                val cName = transformerCycle.compoundOrBlend.clean()
                val transformer = transformerCycle.variantOrTransformer.clean()

                check(transformerCycle.prefix == CycleDescription.PREFIX_TRANSFORMER) {
                    "unexpected non-transformer entry"
                }
                val fName = transformerCycle.freqName.clean()
                val fVals = names.frequencies[fName]
                    ?: transformerFreqs[fName]
                    ?: throw IllegalArgumentException("unresolved frequency $fName")
                val transcoded = transcodeTimes(
                    transformerCycle.start,
                    transformerCycle.duration,
                    fVals
                )
                val decoded = DecodedCycle(
                    compound = cName,
                    dose = null,
                    halfLife = null,
                    start = transcoded.start,
                    duration = transcoded.duration,
                    freqs = transcoded.freqs,
                    transformer = transformer
                )
                validateDecodedCycleStructure(
                    decoded, config, limits,
                    "transformer $cName:$transformer"
                )
                budget.claimDecoded("transformer $cName:$transformer")
                add(decoded)
            }
        }

        return CycleCalculation(decodedCycles, decodedTransformerCycles)
    }

    private fun resolveFrequency(name: FrequencyName): FrequencyValue =
        checkNotNull(names.frequencies[name] ?: names.frequencies[name.clean()]) {
            "unresolved frequency $name"
        }

    /**
     * Expand a ramped cycle into a list of constant-dose [DecodedCycle]s.
     *
     * The expansion preserves the original administration times: each run of consecutive
     * administrations having the same dose becomes one [DecodedCycle] whose frequency values are
     * the exact deltas between those administration times.
     *
     * Administration times are generated and counted directly, without materializing an
     * intermediate list, and both administration and decoded-cycle budgets are checked as groups
     * are formed.
     */
    private suspend fun decodeRampedCycle(
        compoundName: CompoundName, baseDose: Double, start: Duration, duration: Duration,
        freqName: FrequencyName, doseRamp: RampedDose, cInfo: CompoundInfo, budget: DecodeBudget,
    ): List<DecodedCycle> {
        currentCoroutineContext().ensureActive()
        val context = "compound ${compoundName.compound.value} (${compoundName.variant})"
        val tcStart = transcodeDurationTicks(start, tickDuration, "start")
        val tcDuration = transcodeDurationTicks(duration, tickDuration, "duration")
        validateTimelineTicks(tcStart, tcDuration, limits, context)
        val freqTicks = transcodeFrequency(resolveFrequency(freqName), "freqsVals")
        val doseRampFreqTicks = transcodeFrequency(
            resolveFrequency(doseRamp.addFreqName), "doseRamp.freqsVals"
        )

        val scaledBase = baseDose * cInfo.pctActive
        val scaledAdd = doseRamp.addDose * cInfo.pctActive
        if (!scaledBase.isFinite() || !scaledAdd.isFinite()) {
            throw CalcLimitException("$context dose ramp overflow")
        }

        data class Group(val k: Long, val times: MutableList<Int> = mutableListOf())

        val groups = mutableListOf<Group>()
        val freqIter = freqTicks.circularIterator()
        val durationLong = tcDuration.toLong()
        var t = 0L
        var completedIntervals = 0L
        var nextDoseRampBoundary = doseRampFreqTicks.first().toLong()
        var doseRampFreqIdx = 0L
        var stopped = false
        while (t <= durationLong && !stopped) {
            currentCoroutineContext().ensureActive()
            budget.claimRampAdministration(context)
            while (nextDoseRampBoundary <= t) {
                ++completedIntervals
                ++doseRampFreqIdx
                nextDoseRampBoundary += doseRampFreqTicks[
                    (doseRampFreqIdx % doseRampFreqTicks.size).toInt()
                ]
            }
            val dose = scaledBase + completedIntervals.toDouble() * scaledAdd
            if (!dose.isFinite()) {
                throw CalcLimitException("$context ramped dose overflow")
            }
            if (dose <= cutoffMilligrams) {
                // A nonpositive ramp step is monotonic, so once the dose reaches zero (or the
                // cutoff) it can never become positive again. Stop instead of emitting
                // zero/negative doses.
                if (scaledAdd <= 0.0) {
                    stopped = true
                    break
                }
            } else {
                if (dose > limits.maxAdminDoseMilligrams) {
                    throw CalcLimitException(
                        "$context ramped dose $dose mg exceeds maximum " +
                            "${limits.maxAdminDoseMilligrams} mg"
                    )
                }
                val last = groups.lastOrNull()
                if (last != null && last.k == completedIntervals) {
                    last.times.add(t.toInt())
                } else {
                    budget.claimDecoded(context)
                    groups.add(Group(completedIntervals).apply { times.add(t.toInt()) })
                }
            }
            t += freqIter.next().toLong()
        }

        currentCoroutineContext().ensureActive()
        val halfLife = cInfo.halfLife / tickDuration
        val tCmax = cInfo.tCmax / tickDuration
        val decoded = groups.map { group ->
            currentCoroutineContext().ensureActive()
            val groupDose = scaledBase + group.k.toDouble() * scaledAdd
            val groupStartLong = tcStart.toLong() + group.times.first()
            if (groupStartLong > Int.MAX_VALUE) {
                throw CalcLimitException("$context start exceeds Int range")
            }
            val groupStart = groupStartLong.toInt()
            val item = if (group.times.size == 1) {
                // A single dose still needs a positive duration and frequency; [2] prevents a redose.
                DecodedCycle(
                    compound = compoundName.compound.value,
                    dose = groupDose,
                    halfLife = halfLife,
                    start = groupStart,
                    duration = 1,
                    freqs = listOf(2),
                    tCmax = tCmax
                )
            } else {
                DecodedCycle(
                    compound = compoundName.compound.value,
                    dose = groupDose,
                    halfLife = halfLife,
                    start = groupStart,
                    duration = group.times.last() - group.times.first(),
                    freqs = group.times.zipWithNext { a, b -> b - a },
                    tCmax = tCmax
                )
            }
            validateDecodedCycleStructure(item, config, limits, context)
            item
        }
        currentCoroutineContext().ensureActive()
        return decoded
    }

    private data class TranscodedDurations(val start: Int, val duration: Int, val freqs: List<Int>)

    private fun transcodeFrequency(freq: FrequencyValue, context: String): List<Int> {
        if (freq.size > limits.maxFrequencyValues) {
            throw CalcLimitException(
                "$context: frequency list size ${freq.size} exceeds maximum " +
                    "${limits.maxFrequencyValues}"
            )
        }
        return freq.mapIndexed { i, v ->
            val ticks = transcodeDurationTicks(v, tickDuration, "$context[$i]")
            if (ticks <= 0 || ticks > limits.maxTimelineTicks) {
                throw CalcLimitException(
                    "$context[$i] ticks=$ticks must be in 1..${limits.maxTimelineTicks}"
                )
            }
            ticks
        }
    }

    private fun transcodeTimes(start: Duration, duration: Duration, freqs: FrequencyValue): TranscodedDurations =
        TranscodedDurations(
            transcodeDurationTicks(start, tickDuration, "start"),
            transcodeDurationTicks(duration, tickDuration, "duration"),
            transcodeFrequency(freqs, "freqsVals")
        )
}

/** Input to [resolveGroups]; carries only the fields needed to resolve group sentinels. */
internal data class UnresolvedGroup(val prefix: String?, val group: Int)

/** Resolve negative sentinel groups left-to-right, preserving entry order.
 *
 * [CycleDescription.GROUP_AUTO_NEW] picks the next group in the sequence starting from 1 that
 * has not already been claimed by a preceding entry.
 * @return resolved nonnegative group ids, positionally aligned with [cycle]
 */
internal suspend fun resolveGroups(cycle: List<UnresolvedGroup>): List<Int> {
    currentCoroutineContext().ensureActive()
    val claimedGroups = mutableSetOf<Int>()
    var nextNewGroup = 1
    var lastGroup: Int? = null

    return cycle.map { unresolved ->
        val group = when (unresolved.group) {
            CycleDescription.GROUP_AUTO_NEW -> {
                require(unresolved.prefix != CycleDescription.PREFIX_TRANSFORMER) {
                    "auto-new group not allowed for transformer"
                }
                while (nextNewGroup in claimedGroups)
                    ++nextNewGroup
                nextNewGroup++
            }
            CycleDescription.GROUP_COPY_PREVIOUS -> requireNotNull(lastGroup) {
                "copy-previous group has no preceding entry"
            }
            else -> unresolved.group
        }
        claimedGroups += group
        lastGroup = group
        group
    }
}

/** Intermediate step in decoding - the name has been validated but the durations have yet to be handled. */
private data class CycleDescriptionWithValidatedName(
    val compoundName: CompoundName,
    val dose: Double,
    val start: Duration,
    val duration: Duration,
    val freqName: FrequencyName,
    val doseRamp: RampedDose?,
) {
    constructor(
        compoundName: CompoundName,
        dose: Double,
        doseRamp: RampedDose?,
        durations: CycleDescription
    ) : this(
        compoundName, dose, durations.start, durations.duration, durations.freqName, doseRamp
    )
}
