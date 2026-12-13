package com.moshy.drugcalc.db.jooq

import com.moshy.ProxyMap
import com.moshy.drugcalc.types.datasource.DataSourceDelegate
import com.moshy.drugcalc.types.dataentry.*
import org.jooq.DSLContext
import org.jooq.impl.DSL

private typealias DbOperation = (DSLContext) -> Boolean

/** Execute all non-empty entity operations in one transaction, preserving the old batching order. */
private suspend fun AsyncJooq.runBulk(operations: List<DbOperation>): Boolean {
    if (operations.isEmpty())
        return false
    return suspendedBlockingTransaction { ctx ->
        var changed = false
        for (operation in operations) {
            if (operation(ctx))
                changed = true
        }
        changed
    }
}

/** Upsert compounds, blends and frequencies in one transaction.
 *
 * Each entity is handled by its own database function; this layer keeps only the transaction and
 * ordering that used to be expressed as a list of jOOQ query factories.
 */
internal suspend fun AsyncJooq.putBulk(
    compounds: Map<CompoundName, CompoundInfo>,
    blends: Map<BlendName, BlendValue>,
    frequencies: Map<FrequencyName, FrequencyValue>
): Boolean {
    val operations = buildList<DbOperation> {
        if (compounds.isNotEmpty()) {
            val json = compoundsToJson(compounds)
            add { ctx -> callBooleanFunction(ctx, "put_compounds", DSL.`val`(json)) }
        }
        // Compounds must be present before blend components reference them.
        if (blends.isNotEmpty()) {
            val json = blendsToJson(blends)
            add { ctx -> callBooleanFunction(ctx, "put_blends", DSL.`val`(json)) }
        }
        if (frequencies.isNotEmpty()) {
            val json = frequenciesToJson(frequencies)
            add { ctx -> callBooleanFunction(ctx, "put_frequencies", DSL.`val`(json)) }
        }
    }
    return runBulk(operations)
}

/** Apply partial compound updates in one database function call. */
internal suspend fun AsyncJooq.updateCompounds(
    compounds: Map<CompoundName, ProxyMap<CompoundInfo>>
): Boolean {
    if (compounds.isEmpty())
        return false
    return callBooleanFunction("update_compounds", DSL.`val`(compoundUpdatesToJson(compounds)))
}

/** Delete rows in one transaction.
 *
 * Blends are removed first, then compounds, then frequencies, matching the old batch order. A blend
 * that references a compound must be gone before the compound delete hits the RESTRICT foreign key.
 */
internal suspend fun AsyncJooq.deleteBulk(
    compounds: Collection<CompoundName>,
    blends: Collection<BlendName>,
    frequencies: Collection<FrequencyName>
): Boolean {
    val deleteAllCompounds = compounds === DataSourceDelegate.DELETE_ALL_COMPOUNDS
    val deleteAllBlends = blends === DataSourceDelegate.DELETE_ALL_BLENDS
    val deleteAllFrequencies = frequencies === DataSourceDelegate.DELETE_ALL_FREQUENCIES

    val operations = buildList<DbOperation> {
        if (deleteAllBlends || blends.isNotEmpty()) {
            val json = namesToJson(if (deleteAllBlends) emptyList() else blends.map(BlendName::value))
            add { ctx ->
                callBooleanFunction(ctx, "delete_blends", DSL.`val`(json), DSL.`val`(deleteAllBlends))
            }
        }
        if (deleteAllCompounds || compounds.isNotEmpty()) {
            val json = compoundsToDeleteJson(compounds)
            val allVariantsJson = allVariantCompoundsToDeleteJson(compounds)
            add { ctx ->
                callBooleanFunction(
                    ctx,
                    "delete_compounds",
                    DSL.`val`(json),
                    DSL.`val`(allVariantsJson),
                    DSL.`val`(deleteAllCompounds),
                )
            }
        }
        if (deleteAllFrequencies || frequencies.isNotEmpty()) {
            val json = namesToJson(if (deleteAllFrequencies) emptyList() else frequencies.map(FrequencyName::value))
            add { ctx ->
                callBooleanFunction(
                    ctx,
                    "delete_frequencies",
                    DSL.`val`(json),
                    DSL.`val`(deleteAllFrequencies),
                )
            }
        }
    }
    return runBulk(operations)
}
