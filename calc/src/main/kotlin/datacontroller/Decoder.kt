package com.moshy.drugcalc.calc.datacontroller

import com.moshy.containers.circularIterator
import com.moshy.drugcalc.calc.calc.*
import com.moshy.drugcalc.types.calccommand.*
import com.moshy.drugcalc.types.dataentry.*
import kotlin.collections.iterator
import kotlin.math.*
import kotlin.time.Duration

/**
 * Decodes a symbolic cycle given [config], [names], and [transformerFreqs] into something
 * [evaluateDecodedCycle] can work with.
 */
class Decoder(
    config: Config,
    private val names: Data,
    /** frequency names reserved for transformers, like "." for every time tick. */
    transformerFreqs: Map<FrequencyName, FrequencyValue> = emptyMap()
) {
    private val tickDuration = config.tickDuration
    private val cutoffMilligrams = config.cutoffMilligrams

    private val blendSums = names.blends.mapValues { (_, v) -> v.values.sum() }

    private val transformerFreqs = generateTransformerFreqs(config) +
            transformerFreqs.mapKeys { (k, _) -> k.clean() }

    /** Decode [cycle] into a map of group id to [CycleCalculation].
     * Each [CycleDescription] is routed to the list for its [CycleDescription.group] value
     * (defaulting to 0) and decoded independently. Negative sentinel groups are resolved first:
     * [CycleDescription.GROUP_AUTO_NEW] becomes the next group in the sequence starting from 1
     * not yet claimed by a preceding entry, and [CycleDescription.GROUP_COPY_PREVIOUS] copies the
     * group of the preceding entry.
     * @throws IllegalArgumentException if a copy-previous group has no preceding entry
     * @throw IllegalStateException on name resulution because invalid [names] was supplied
     */
    fun decode(
        cycle: List<CycleDescription>,
        checkCancelled: () -> Unit = {},
    ): Map<Int, CycleCalculation> {
        val resolvedGroups = resolveGroups(
            cycle.map {
                checkCancelled()
                UnresolvedGroup(it.prefix, it.group)
            },
            checkCancelled,
        )
        return cycle.zip(resolvedGroups)
            .groupBy { (_, group) -> group }
            .mapValues { (_, entries) ->
                decodeGroup(entries.map { (description, _) -> description }, checkCancelled)
            }
    }

    private fun decodeGroup(
        cycle: List<CycleDescription>,
        checkCancelled: () -> Unit,
    ): CycleCalculation {
        val transformerCycles: MutableList<CycleDescription> = mutableListOf()

        // pass 1: expand blends and resolve names
        val expandedCycles = buildList {
            for (compoundOrTransformer in cycle) {
                checkCancelled()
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
                        // blendSums is generated from names.blends so assert non-null
                        val blendSum = blendSums[bn]!!
                        for ((cName, cDose) in entry) {
                            checkCancelled()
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

        // pass 2: decode compounds
        val decodedCycles = buildList {
            for (expandedCycle in expandedCycles) {
                checkCancelled()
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
                    add(
                        DecodedCycle(
                            compound = cName.compound.value,
                            dose = expandedCycle.dose * cInfo.pctActive,
                            halfLife = cInfo.halfLife / tickDuration,
                            start = transcoded.start,
                            duration = transcoded.duration,
                            freqs = transcoded.freqs,
                            tCmax = cInfo.tCmax / tickDuration
                        )
                    )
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
                            checkCancelled,
                        )
                    )
                }
            }
        }

        require(decodedCycles.isNotEmpty()) {
            "cycle doesn't have any compounds"
        }

        // pass 3: decode transformers
        val decodedTransformerCycles = buildList {
            for (transformerCycle in transformerCycles) {
                checkCancelled()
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
                add(
                    DecodedCycle(
                        compound = cName,
                        dose = null,
                        halfLife = null,
                        start = transcoded.start,
                        duration = transcoded.duration,
                        freqs = transcoded.freqs,
                        transformer = transformer
                    )
                )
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
     */
    private fun decodeRampedCycle(
        compoundName: CompoundName,
        baseDose: Double,
        start: Duration,
        duration: Duration,
        freqName: FrequencyName,
        doseRamp: RampedDose,
        cInfo: CompoundInfo,
        checkCancelled: () -> Unit,
    ): List<DecodedCycle> {
        checkCancelled()
        val tcStart = start.transcode("start")
        val tcDuration = duration.transcode("duration")
        val freqTicks = resolveFrequency(freqName).mapIndexed { i, v ->
            v.transcode("freqsVals[$i]")
        }
        val doseRampFreqTicks = resolveFrequency(doseRamp.addFreqName).mapIndexed { i, v ->
            v.transcode("doseRamp.freqsVals[$i]")
        }

        val scaledBase = baseDose * cInfo.pctActive
        val scaledAdd = doseRamp.addDose * cInfo.pctActive

        // administration times, relative to start
        val administrationTimes = buildList {
            var t = 0
            val freqIter = freqTicks.circularIterator()
            while (t <= tcDuration) {
                checkCancelled()
                add(t)
                t += freqIter.next()
            }
        }

        data class Group(val k: Int, val times: MutableList<Int> = mutableListOf())

        val groups = mutableListOf<Group>()
        var completedIntervals = 0
        var nextDoseRampBoundary = doseRampFreqTicks.first()
        var doseRampFreqIdx = 0
        for (t in administrationTimes) {
            checkCancelled()
            while (nextDoseRampBoundary <= t) {
                checkCancelled()
                ++completedIntervals
                ++doseRampFreqIdx
                nextDoseRampBoundary += doseRampFreqTicks[
                    doseRampFreqIdx % doseRampFreqTicks.size
                ]
            }
            val dose = scaledBase + completedIntervals * scaledAdd
            // DecodedCycle requires a positive dose; doses at or below the cutoff produce no data.
            if (dose <= cutoffMilligrams) {
                // A nonpositive ramp step is monotonic, so once the dose reaches zero (or the
                // cutoff) it can never become positive again. Stop instead of emitting
                // zero/negative doses.
                if (scaledAdd <= 0.0)
                    break
                continue
            }
            val last = groups.lastOrNull()
            if (last != null && last.k == completedIntervals)
                last.times.add(t)
            else
                groups.add(Group(completedIntervals).apply { times.add(t) })
        }

        val halfLife = cInfo.halfLife / tickDuration
        val tCmax = cInfo.tCmax / tickDuration
        return groups.map { group ->
            checkCancelled()
            val groupDose = scaledBase + group.k * scaledAdd
            val groupStart = tcStart + group.times.first()
            if (group.times.size == 1) {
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
        }
    }

    private data class TranscodedDurations(
        val start: Int,
        val duration: Int,
        val freqs: List<Int>,
    )

    private fun transcodeTimes(
        start: Duration,
        duration: Duration,
        freqs: List<Duration>
    ): TranscodedDurations =
        TranscodedDurations(
            start.transcode("start"),
            duration.transcode("duration"),
            freqs.mapIndexed { i, v -> v.transcode("freqsVals[$i]") }
        )

    private fun Duration.transcode(context: String): Int {
        val div = this / tickDuration
        val contextStr by lazy { "$context=$this" }
        require(floor(div) == ceil(div)) {
            "$contextStr not compatible with tickDuration=$tickDuration"
        }
        require(div.absoluteValue < Int.MAX_VALUE) {
            "$contextStr out of range for Int"
        }
        return div.toInt()
    }

}

/** Input to [resolveGroups]; carries only the fields needed to resolve group sentinels. */
internal data class UnresolvedGroup(val prefix: String?, val group: Int)

/** Resolve negative sentinel groups left-to-right, preserving entry order.
 *
 * [CycleDescription.GROUP_AUTO_NEW] picks the next group in the sequence starting from 1 that
 * has not already been claimed by a preceding entry.
 * @return resolved nonnegative group ids, positionally aligned with [cycle]
 */
internal fun resolveGroups(
    cycle: List<UnresolvedGroup>,
    checkCancelled: () -> Unit = {},
): List<Int> {
    val claimedGroups = mutableSetOf<Int>()
    var nextNewGroup = 1
    var lastGroup: Int? = null

    return cycle.map { unresolved ->
        checkCancelled()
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

