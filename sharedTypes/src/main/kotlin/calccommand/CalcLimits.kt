package com.moshy.drugcalc.types.calccommand

import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.toDuration

/**
 * Upper bounds and validity ranges applied to calculation requests.
 *
 * These limits are deliberately expressed as a small, immutable value object so they can be
 * provided as a singleton (and overridden in tests) without leaking tunables into request data.
 * The defaults below are the deployed profile:
 *
 * * most caps use the "one year at the default 1.5h tick" sizing (for example timeline
 *   [maxTimelineTicks] = 6,400 ticks, about 400 days);
 * * [maxEffectiveTailWall] is the stricter 300-day wall-clock tail cap;
 * * [maxHalfLife] is the 30-day default;
 * * [maxAdminDoseMilligrams] is the generous 10,000 mg absolute dose backstop.
 *
 * ## Validation and tunability caveats
 *
 * 1. Request/model constructors validate only structural invariants (positivity, finiteness,
 *    non-empty lists). Resource limits are checked in calculation preflight/decode with the
 *    configured [CalcLimits], before large derived collections are allocated. If these values
 *    become tunable from deployment configuration, keep that split: putting a default cap in a
 *    shared data-class `init` makes permissive test/performance overrides impossible to
 *    deserialize.
 * 2. Keep the absolute hard ceilings and positive/finite invariants in code even if the effective
 *    limits become configurable. A configuration error must not be able to disable allocation
 *    guards.
 * 3. Limits interact rather than acting as independent budgets:
 *    [maxEffectiveTailWall] and [maxLastReleaseTicks] both bound the decay tail (wall-clock and
 *    tick-count respectively); whichever binds first wins. Wall-clock caps stop ultra-long
 *    half-lives at coarse ticks, while tick caps stop allocation/CPU blowups at fine ticks.
 * 4. The effective dose/tail envelope is
 *    `tCmax + halfLife * log2(max(effectiveDose, cutoff) / cutoff)`. Because the dose term is
 *    logarithmic, [maxAdminDoseMilligrams] is only an absolute sanity backstop; the half-life
 *    and effective-tail caps are what prevent long-tail amplification.
 * 5. [maxComputedWork] and [maxOutputPoints] must continue to bound totals across all groups,
 *    compounds and transformers. Per-item caps alone do not prevent combining many items near
 *    their individual maxima.
 * 6. If limits are lowered in production, make sure existing data (for example compounds with
 *    half-lives or frequencies stored before the limit) can still be read; calculation requests
 *    referencing entries outside the effective limits will return a 400 validation error.
 * 7. A permissive test profile (for timeout/cancellation or multi-second performance tests) should
 *    be selected explicitly through dependency injection or a test constructor parameter. It
 *    must never be reachable from production request/configuration input, and tests should still
 *    have at least one case exercising the deployment defaults.
 */
data class CalcLimits(
    val maxCycleEntries: Int = 128,
    val maxDecodedCycles: Int = 512,
    val maxTimelineTicks: Int = 6_400,
    val maxTCmaxTicks: Int = 2_000,
    val minTickDuration: Duration = 1.toDuration(DurationUnit.MINUTES),
    val maxTickDuration: Duration = 30.toDuration(DurationUnit.DAYS),
    val minCutoffMilligrams: Double = 1e-4,
    val maxCutoffMilligrams: Double = 1e4,
    val maxBlendComponents: Int = 4,
    val maxFrequencyValues: Int = 16,
    val maxRampAdministrations: Int = 6_400,
    val maxLastReleaseTicks: Int = 8_000,
    val maxOutputPoints: Int = 64_000,
    val maxComputedWork: Long = 16_000_000L,
    val maxEffectiveTailWall: Duration = 300.toDuration(DurationUnit.DAYS),
    val maxHalfLife: Duration = 30.toDuration(DurationUnit.DAYS),
    val maxAdminDoseMilligrams: Double = 10_000.0,
) {
    init {
        require(maxCycleEntries > 0) { "maxCycleEntries must be positive" }
        require(maxDecodedCycles > 0) { "maxDecodedCycles must be positive" }
        require(maxTimelineTicks > 0) { "maxTimelineTicks must be positive" }
        require(maxTCmaxTicks > 0) { "maxTCmaxTicks must be positive" }
        require(minTickDuration.isFinite() && minTickDuration.isPositive()) {
            "minTickDuration must be finite and positive"
        }
        require(maxTickDuration.isFinite() && maxTickDuration.isPositive()) {
            "maxTickDuration must be finite and positive"
        }
        require(minTickDuration <= maxTickDuration) {
            "minTickDuration must not exceed maxTickDuration"
        }
        require(minCutoffMilligrams.isFinite() && minCutoffMilligrams > 0.0) {
            "minCutoffMilligrams must be finite and positive"
        }
        require(maxCutoffMilligrams.isFinite() && maxCutoffMilligrams > 0.0) {
            "maxCutoffMilligrams must be finite and positive"
        }
        require(minCutoffMilligrams <= maxCutoffMilligrams) {
            "minCutoffMilligrams must not exceed maxCutoffMilligrams"
        }
        require(maxBlendComponents >= 2) { "maxBlendComponents must be at least 2" }
        require(maxFrequencyValues > 0) { "maxFrequencyValues must be positive" }
        require(maxRampAdministrations > 0) { "maxRampAdministrations must be positive" }
        require(maxLastReleaseTicks > 0) { "maxLastReleaseTicks must be positive" }
        require(maxOutputPoints > 0) { "maxOutputPoints must be positive" }
        require(maxComputedWork > 0L) { "maxComputedWork must be positive" }
        require(maxEffectiveTailWall.isFinite() && maxEffectiveTailWall.isPositive()) {
            "maxEffectiveTailWall must be finite and positive"
        }
        require(maxHalfLife.isFinite() && maxHalfLife.isPositive()) {
            "maxHalfLife must be finite and positive"
        }
        require(maxAdminDoseMilligrams.isFinite() && maxAdminDoseMilligrams > 0.0) {
            "maxAdminDoseMilligrams must be finite and positive"
        }
    }

    companion object {
        /** Deployed defaults. */
        val DEFAULT: CalcLimits = CalcLimits()
    }
}
