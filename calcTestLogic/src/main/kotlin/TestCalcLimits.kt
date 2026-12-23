package com.moshy.drugcalc.calctest

import com.moshy.drugcalc.types.calccommand.CalcLimits
import kotlin.time.DurationUnit
import kotlin.time.toDuration

/**
 * Deliberately permissive limits for cancellation and multi-second performance tests that need
 * to exercise paths the production protection limits would otherwise reject. Never use this for
 * endpoint correctness tests: at least one test should always run with [CalcLimits.DEFAULT].
 */
object TestCalcLimits {
    val PERMISSIVE: CalcLimits = CalcLimits(
        maxCycleEntries = 1_000_000,
        maxDecodedCycles = 1_000_000,
        maxTimelineTicks = 10_000_000,
        maxTCmaxTicks = 10_000_000,
        minTickDuration = 1.toDuration(DurationUnit.MILLISECONDS),
        maxTickDuration = 1_000_000.toDuration(DurationUnit.DAYS),
        minCutoffMilligrams = 1e-12,
        maxCutoffMilligrams = 1e12,
        maxBlendComponents = 1_000_000,
        maxFrequencyValues = 1_000_000,
        maxRampAdministrations = 10_000_000,
        maxLastReleaseTicks = 10_000_000,
        maxOutputPoints = Int.MAX_VALUE,
        maxComputedWork = Long.MAX_VALUE,
        maxEffectiveTailWall = 1_000_000.toDuration(DurationUnit.DAYS),
        maxHalfLife = 1_000_000.toDuration(DurationUnit.DAYS),
        maxAdminDoseMilligrams = 1e12,
    )
}
