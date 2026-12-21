package com.moshy.drugcalc.db.jooq

import com.moshy.containers.ListAsSortedSet
import com.moshy.containers.assertIsSortedSet
import com.moshy.drugcalc.db.generated.tables.Compounds.Companion.COMPOUNDS
import com.moshy.drugcalc.types.dataentry.*
import org.jooq.impl.DSL.row

internal suspend fun AsyncJooq.getVariantsForCompounds(
    names: Collection<CompoundBase>
): Map<CompoundBase, ListAsSortedSet<String>> =
    if (names.isEmpty()) {
        emptyMap()
    } else {
        dsl {
            select(COMPOUNDS.NAME, COMPOUNDS.VARIANT)
                .from(COMPOUNDS)
                .where(COMPOUNDS.NAME.`in`(names.map { it.value }))
                .orderBy(COMPOUNDS.NAME, COMPOUNDS.VARIANT)
        }.run {
            buildMap<CompoundBase, MutableList<String>> {
                suspendedBlockingFetch {
                    forEachLazy { (name, variant) ->
                        requireNotNull(name) { "null compound" }
                        requireNotNull(variant) { "null variant" }
                        getOrPut(CompoundBase(name)) { mutableListOf() }.add(variant)
                    }
                }
            }.mapValues { (_, variants) ->
                when (variants) {
                    listOf("") -> emptyList<String>().assertIsSortedSet()
                    else -> variants.assertIsSortedSet()
                }
            }
        }
    }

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
