package com.moshy.drugcalc.cmdclient.states

import com.moshy.drugcalc.cmdclient.AppState
import com.moshy.drugcalc.cmdclient.io.*
import com.moshy.drugcalc.cmdclient.io.UrlStringSerializer.Companion.encode
import com.moshy.drugcalc.common.*
import com.moshy.drugcalc.types.dataentry.*
import com.moshy.ProxyMap
import com.moshy.containers.*
import kotlinx.serialization.*
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.*
import java.lang.ref.WeakReference

@Serializable(with = ForDataSerializer::class)
internal class ForData(initialData: Data = Data()) {
    val logger = logger("${AppState.NAME}:data")

    var currentSection: CurrentSection? = null
    var newEntries: Data = initialData

    var app: WeakReference<AppState>? = null

    sealed interface CurrentSection {
        // save name to avoid a type check
        val name: String

        val editPage: MutableMap<out Comparable<*>, out Any>
        fun produceName(tokens: List<String>): Any

        class Compounds(
            override val name: String = "compounds",
            override val editPage: MutableMap<CompoundName, CompoundInfo> = mutableMapOf(),
        ) : CurrentSection {
            override fun produceName(tokens: List<String>) =
                produceCompoundName(tokens)
        }

        class Blends(
            override val name: String = "blends",
            override val editPage: MutableMap<BlendName, BlendValue> = mutableMapOf(),
        ) : CurrentSection {
            override fun produceName(tokens: List<String>) =
                produceBlendName(tokens)
        }

        class Frequencies(
            override val name: String = "frequencies",
            override val editPage: MutableMap<FrequencyName, FrequencyValue> = mutableMapOf(),
        ) : CurrentSection {
            override fun produceName(tokens: List<String>) =
                produceFrequencyName(tokens)
        }

        class CompoundsUpdater(
            override val name: String = "compounds[updater]",
            override val editPage: MutableMap<CompoundName, ProxyMap<CompoundInfo>> = mutableMapOf()
        ) : CurrentSection {
            override fun produceName(tokens: List<String>) = produceCompoundName(tokens)

        }

    }

    suspend fun fetchCompoundBaseNamesResult(): BulkFetchResult<CompoundBase> {
        val remote = checkNotNull(app?.get()).fetchPaginatedSortedList<CompoundBase>(
            "/api/data/compounds",
        ) { it.value }
        val local = buildList {
            addAll(newEntries.compounds.keys.map { it.compound })
            (currentSection as? CurrentSection.Compounds)?.let { edit ->
                addAll(edit.editPage.keys.map { it.compound })
            }
        }
        return remote.mergeWith(local)
    }

    suspend fun fetchCompoundBaseNames(): ListAsSortedSet<CompoundBase> =
        fetchCompoundBaseNamesResult().items.assertIsSortedSet()

    suspend fun fetchCompoundVariantNamesResult(cb: CompoundBase): BulkFetchResult<String> {
        val remote = checkNotNull(app?.get()).fetchPaginatedSortedList<String>(
            "/api/data/compounds/${cb.value.encode()}",
        ) { it }
        val local = buildList {
            addAll(newEntries.compounds.keys
                .filter { it.compound == cb }
                .map { it.variant })
            (currentSection as? CurrentSection.Compounds)?.let { edit ->
                addAll(edit.editPage.keys
                    .filter { it.compound == cb }
                    .map { it.variant })
            }
        }
        return remote.mergeWith(local)
    }

    suspend fun fetchCompoundVariantNames(cb: CompoundBase): ListAsSortedSet<String> =
        fetchCompoundVariantNamesResult(cb).items.assertIsSortedSet()

    suspend fun fetchBlendNamesResult(): BulkFetchResult<BlendName> {
        val remote = checkNotNull(app?.get()).fetchPaginatedSortedList<BlendName>(
            "/api/data/blends",
        ) { it.value }
        val local = buildList {
            addAll(newEntries.blends.keys)
            (currentSection as? CurrentSection.Blends)?.let { edit ->
                addAll(edit.editPage.keys)
            }
        }
        return remote.mergeWith(local)
    }

    suspend fun fetchBlendNames(): ListAsSortedSet<BlendName> =
        fetchBlendNamesResult().items.assertIsSortedSet()

    suspend fun fetchFrequencyNamesResult(): BulkFetchResult<FrequencyName> {
        val remote = checkNotNull(app?.get()).fetchPaginatedSortedList<FrequencyName>(
            "/api/data/frequencies",
        ) { it.value }
        val local = buildList {
            addAll(newEntries.frequencies.keys)
            (currentSection as? CurrentSection.Frequencies)?.let { edit ->
                addAll(edit.editPage.keys)
            }
        }
        return remote.mergeWith(local)
    }

    suspend fun fetchFrequencyNames(): ListAsSortedSet<FrequencyName> =
        fetchFrequencyNamesResult().items.assertIsSortedSet()

    suspend fun fetchCompoundValue(cn: CompoundName): CompoundInfo {
        newEntries.compounds[cn]?.let { return it }
        (currentSection as? CurrentSection.Compounds)?.let { edit ->
            edit.editPage[cn]?.let { return it }
        }
        return checkNotNull(app?.get()).doRequest<CompoundInfo>(NetRequestMethod.Get,
            "/api/data/compounds" +
                "/${cn.compound.value.encode()}" +
                "/${cn.variant.takeIf { it.isNotEmpty() }?.encode() ?: "-"}"
        )
    }

    suspend fun fetchBlendValue(bn: BlendName): BlendValue {
        newEntries.blends[bn]?.let { return it }
        (currentSection as? CurrentSection.Blends)?.let { edit ->
            edit.editPage[bn]?.let { return it }
        }
        return checkNotNull(app?.get()).doRequest<BlendValue>(NetRequestMethod.Get,
            "/api/data/blends" +
                "/${bn.value.encode()}"
        )
    }

    suspend fun fetchFrequencyValue(fn: FrequencyName): FrequencyValue {
        newEntries.frequencies[fn]?.let { return it }
        (currentSection as? CurrentSection.Frequencies)?.let { edit ->
            edit.editPage[fn]?.let { return it }
        }
        return checkNotNull(app?.get()).doRequest<FrequencyValue>(NetRequestMethod.Get,
            "/api/data/frequencies" +
                "/${fn.value.encode()}"
        )
    }
}

internal fun <R> Data.mapAll(block: (Map<out Comparable<*>, Any>) -> R): List<R> =
    buildList {
        add(block(compounds))
        add(block(blends))
        add(block(frequencies))
    }

private fun paginatedUrl(endpoint: String, from: String?, limit: Int?): String {
    val params = buildList {
        from?.let { add("from=${it.encode()}") }
        limit?.let { add("limit=$limit") }
    }
    if (params.isEmpty()) return endpoint
    return "$endpoint?${params.joinToString("&")}"
}

private suspend inline fun <reified T : Comparable<T>> AppState.fetchPaginatedSortedList(
    endpoint: String,
    crossinline encodeCursor: (T) -> String,
): BulkFetchResult<T> {
    val result = fetchAllPages<T>(pageSize = 20) { after, limit ->
        val url = paginatedUrl(endpoint, after?.let(encodeCursor), limit)
        doRequest<List<T>>(NetRequestMethod.Get, url).assertIsSortedSet().list
    }
    return result
}

private fun <T : Comparable<T>> BulkFetchResult<T>.mergeWith(local: Collection<T>): BulkFetchResult<T> {
    val merged = buildList {
        addAll(items)
        addAll(local)
    }.distinct().sorted()
    return BulkFetchResult(merged, stop)
}

private fun produceCompoundName(tokens: List<String>): CompoundName {
    val base = tokens.getOrNull(0)?.let(::CompoundBase)
        ?: throw IllegalArgumentException("expected compound name")
    val variant = tokens.getOrElse(1) { "" }
    return CompoundName(base, variant)
}

private fun produceBlendName(tokens: List<String>): BlendName {
    val bn = tokens.getOrNull(0)?.let(::BlendName)
        ?: throw IllegalArgumentException("expected blend name")
    return bn
}

private fun produceFrequencyName(tokens: List<String>): FrequencyName {
    val fn = tokens.getOrNull(0)?.let(::FrequencyName)
        ?: throw IllegalArgumentException("expected frequency name")
    return fn
}

internal object ForDataSerializer : KSerializer<ForData> {
    val dataSerializer = serializer<Data>()

    override val descriptor = SerialDescriptor($$"ForData$Data", dataSerializer.descriptor)

    override fun serialize(encoder: Encoder, value: ForData) =
        encoder.encodeSerializableValue(dataSerializer, value.newEntries)

    override fun deserialize(decoder: Decoder): ForData =
        ForData(decoder.decodeSerializableValue(dataSerializer))
}
