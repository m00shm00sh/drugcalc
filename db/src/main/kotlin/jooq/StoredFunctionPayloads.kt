package com.moshy.drugcalc.db.jooq

import com.moshy.ProxyMap
import com.moshy.drugcalc.types.dataentry.*
import kotlin.time.Duration
import kotlinx.serialization.json.*

/* JSON payloads for the database functions in V004__Add_data_functions.sql.
 *
 * The shapes are deliberately flat and use the column names of the corresponding tables, so the
 * SQL side can feed them directly to jsonb_to_recordset/jsonb_array_elements.
 */

internal fun compoundsToJson(compounds: Map<CompoundName, CompoundInfo>): String =
    buildJsonArray {
        for ((name, info) in compounds) addJsonObject {
            put("name", name.compound.value)
            put("variant", name.variant)
            put("half_life_secs", info.halfLife.toWholeSeconds())
            put("pct_active", info.pctActive)
            put("note", info.note)
            put("t_cmax_secs", info.tCmax.toWholeSeconds())
        }
    }.toString()

internal fun blendsToJson(blends: Map<BlendName, BlendValue>): String =
    buildJsonArray {
        for ((name, value) in blends) addJsonObject {
            put("name", name.value)
            put("note", value.note)
            putJsonArray("components") {
                for ((component, dose) in value) addJsonObject {
                    put("compound", component.compound.value)
                    put("variant", component.variant)
                    put("dose", dose)
                }
            }
        }
    }.toString()

internal fun frequenciesToJson(frequencies: Map<FrequencyName, FrequencyValue>): String =
    buildJsonArray {
        for ((name, value) in frequencies) addJsonObject {
            put("name", name.value)
            putJsonArray("items") {
                for (duration in value) add(duration.toWholeSeconds())
            }
        }
    }.toString()

internal fun compoundUpdatesToJson(updates: Map<CompoundName, ProxyMap<CompoundInfo>>): String =
    buildJsonArray {
        for ((name, change) in updates) addJsonObject {
            put("name", name.compound.value)
            put("variant", name.variant)
            for ((key, value) in change) {
                checkNotNull(value) { "null update value for $key" }
                when (key) {
                    "halfLife" -> put("half_life_secs", (value as Duration).toWholeSeconds())
                    "pctActive" -> put("pct_active", value as Double)
                    "note" -> put("note", value as String)
                    "tCmax" -> put("t_cmax_secs", (value as Duration).toWholeSeconds())
                    else -> error("unknown compound field $key")
                }
            }
        }
    }.toString()

internal fun compoundsToDeleteJson(compounds: Collection<CompoundName>): String =
    buildJsonArray {
        for (name in compounds) {
            if (name.selectAllVariants)
                continue
            addJsonObject {
                put("name", name.compound.value)
                put("variant", name.variant)
            }
        }
    }.toString()

internal fun allVariantCompoundsToDeleteJson(compounds: Collection<CompoundName>): String =
    buildJsonArray {
        for (name in compounds) {
            if (name.selectAllVariants)
                add(name.compound.value)
        }
    }.toString()

internal fun namesToJson(names: Collection<String>): String =
    buildJsonArray {
        names.forEach(::add)
    }.toString()

/* Parsing helpers for the one-to-many read functions. */

internal fun parseBlend(componentsJson: String, note: String): BlendValue {
    val components = buildMap {
        for (element in Json.parseToJsonElement(componentsJson).jsonArray) {
            val component = element.jsonObject
            val name = CompoundName(
                CompoundBase(component.getValue("compound").jsonPrimitive.content),
                component.getValue("variant").jsonPrimitive.content
            )
            put(name, component.getValue("dose").jsonPrimitive.double)
        }
    }
    return BlendValue(components, note)
}

internal fun parseFrequency(intervalsJson: String): FrequencyValue =
    FrequencyValue(
        Json.parseToJsonElement(intervalsJson).jsonArray.map {
            it.jsonPrimitive.int.toDuration()
        }
    )
