package com.moshy.drugcalc.db.jooq

import com.moshy.drugcalc.types.dataentry.*
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType

/** Fetch blends through the one-to-many stored function.
 *
 * The function returns one row per blend with its components already aggregated, so this no longer
 * depends on the order of a join result or on manually tracking the current blend.
 */
internal suspend fun AsyncJooq.getBlends(
    names: Collection<BlendName>
): Map<BlendName, BlendValue> {
    if (names.isEmpty())
        return emptyMap()
    return dsl {
        select(
            DSL.field("blend_name", SQLDataType.VARCHAR),
            DSL.field("blend_note", SQLDataType.VARCHAR),
            DSL.field("components", SQLDataType.VARCHAR),
        ).from(
            DSL.table("get_blends({0})", DSL.`val`(namesToJson(names.map(BlendName::value))))
        )
    }.run {
        buildMap {
            suspendedBlockingFetch {
                forEachLazy { (blendName, note, components) ->
                    requireNotNull(blendName) { "null blend name" }
                    requireNotNull(note) { "null blend note" }
                    requireNotNull(components) { "null blend components" }
                    this@buildMap[BlendName(blendName)] = parseBlend(components, note)
                }
            }
        }
    }
}
