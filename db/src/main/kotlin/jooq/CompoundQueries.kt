package com.moshy.drugcalc.db.jooq

import com.moshy.drugcalc.db.generated.tables.Compounds.Companion.COMPOUNDS
import com.moshy.drugcalc.types.dataentry.*
import org.jooq.impl.DSL.row

internal suspend fun AsyncJooq.getCompounds(names: Collection<CompoundName>): Map<CompoundName, CompoundInfo> =
    dsl {
        select(
            COMPOUNDS.NAME, COMPOUNDS.VARIANT,
            COMPOUNDS.HALF_LIFE_SECS, COMPOUNDS.PCT_ACTIVE,
            COMPOUNDS.NOTE, COMPOUNDS.T_CMAX_SECS
        )
            .from(COMPOUNDS)
            .where(
                row(COMPOUNDS.NAME, COMPOUNDS.VARIANT)
                    .`in`(names.map { row(it.compound.value, it.variant) })
            )
    }.run {
        buildMap {
            suspendedBlockingFetch {
                forEachLazy { (name, variant, halfLifeSecs, pctActive, note, tCmaxSecs) ->
                    requireNotNull(name) { "null compound" }
                    requireNotNull(variant) { "null variant" }
                    requireNotNull(halfLifeSecs) { "null halfLife" }
                    requireNotNull(pctActive) { "null pctActive" }
                    requireNotNull(note) { "null note" }
                    requireNotNull(tCmaxSecs) { "null tCmax" }
                    val cName = CompoundName(CompoundBase(name), variant)
                    val cInfo = CompoundInfo(
                        halfLifeSecs.toDuration(), pctActive, note, tCmaxSecs.toDuration()
                    )
                    put(cName, cInfo)
                }
            }
        }
    }
