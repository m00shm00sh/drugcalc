package com.moshy.drugcalc.cmdclient.handlers

import com.moshy.drugcalc.cmdclient.io.BulkPushStop
import com.moshy.drugcalc.cmdclient.io.BulkRetryPolicy
import com.moshy.drugcalc.cmdclient.io.pushMapWithRetry
import com.moshy.drugcalc.types.dataentry.*
import kotlin.time.Duration

internal data class DataPushResult(
    val remaining: Data,
    val applied: Int,
    val stop: BulkPushStop? = null,
)

internal fun Data.totalEntries(): Int =
    compounds.size + blends.size + frequencies.size

/**
 * Pushes new data in dependency order while retaining unsent/pending entries.
 *
 * Frequencies are independent and go first. Compounds must fully complete before blends are
 * attempted because blends can reference compounds. Each section is chunked independently so
 * successful chunks can be removed from the caller's pending Data before retrying the rest.
 */
internal suspend fun pushDataWithRetry(
    data: Data,
    policy: BulkRetryPolicy = BulkRetryPolicy.DEFAULT,
    sleep: (suspend (Duration) -> Unit)? = null,
    sendCompounds: suspend (Map<CompoundName, CompoundInfo>) -> Unit,
    sendBlends: suspend (Map<BlendName, BlendValue>) -> Unit,
    sendFrequencies: suspend (Map<FrequencyName, FrequencyValue>) -> Unit,
): DataPushResult {
    var pending = data
    var applied = 0

    val frequenciesResult = pushMapWithRetry(
        pending.frequencies,
        policy,
        sleep,
        sendFrequencies,
    )
    applied += frequenciesResult.applied
    pending = pending.copy(frequencies = frequenciesResult.remaining)
    frequenciesResult.stop?.let { stop ->
        return DataPushResult(pending, applied, stop)
    }

    val compoundsResult = pushMapWithRetry(
        pending.compounds,
        policy,
        sleep,
        sendCompounds,
    )
    applied += compoundsResult.applied
    pending = pending.copy(compounds = compoundsResult.remaining)
    compoundsResult.stop?.let { stop ->
        return DataPushResult(pending, applied, stop)
    }

    val blendsResult = pushMapWithRetry(
        pending.blends,
        policy,
        sleep,
        sendBlends,
    )
    applied += blendsResult.applied
    pending = pending.copy(blends = blendsResult.remaining)
    return DataPushResult(pending, applied, blendsResult.stop)
}

