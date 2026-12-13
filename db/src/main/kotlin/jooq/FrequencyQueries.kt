package com.moshy.drugcalc.db.jooq

import com.moshy.drugcalc.types.dataentry.*
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType

/** Fetch frequencies through the one-to-many stored function.
 *
 * The function returns one row per frequency with its items already aggregated in item_index
 * order, so this no longer relies on a joined row order or manual grouping.
 */
internal suspend fun AsyncJooq.getFrequencies(
    names: Collection<FrequencyName>
): Map<FrequencyName, FrequencyValue> {
    if (names.isEmpty())
        return emptyMap()
    return dsl {
        select(
            DSL.field("freq_name", SQLDataType.VARCHAR),
            DSL.field("intervals", SQLDataType.VARCHAR),
        ).from(
            DSL.table("get_frequencies({0})", DSL.`val`(namesToJson(names.map(FrequencyName::value))))
        )
    }.run {
        buildMap {
            suspendedBlockingFetch {
                forEachLazy { (freqName, intervals) ->
                    requireNotNull(freqName) { "null frequency name" }
                    requireNotNull(intervals) { "null frequency items" }
                    this@buildMap[FrequencyName(freqName)] = parseFrequency(intervals)
                }
            }
        }
    }
}
