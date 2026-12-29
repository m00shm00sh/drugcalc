package com.moshy.drugcalc.server.http.routing

import com.moshy.containers.assertIsSortedSet
import com.moshy.drugcalc.types.dataentry.*
import com.moshy.drugcalc.calc.datacontroller.*
import com.moshy.drugcalc.calc.datacontroller.DataController.Companion.DONT_EXPAND_BLEND_COMPOUNDS
import com.moshy.drugcalc.server.http.plugins.*
import com.moshy.drugcalc.common.*
import com.moshy.drugcalc.common.metrics.incrementCounter
import com.moshy.drugcalc.server.http.JwtService
import com.moshy.ProxyMap
import com.moshy.drugcalc.calc.calc.*
import com.moshy.drugcalc.server.http.routing.util.*
import com.moshy.drugcalc.server.util.*
import com.moshy.drugcalc.types.calccommand.TransformerInfo
import io.ktor.resources.*
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.plugins.origin
import io.ktor.server.request.path
import io.ktor.server.routing.*
import io.micrometer.core.instrument.MeterRegistry
import kotlin.time.Duration

private val dataApiLogger = logger("server: DataApi")

private fun ApplicationCall.noPageEnabled(
    requested: Boolean,
    meterRegistry: MeterRegistry?,
): Boolean {
    if (!requested)
        return false
    val username = JwtService.getUser(this)
    if (JwtService.getIsAdmin(this) == true) {
        meterRegistry.incrementCounter("drugcalc.pagination.nopage_allowed")
        return true
    }
    val principal = if (username == null) "anonymous" else "non_admin"
    meterRegistry.incrementCounter(
        "drugcalc.pagination.nopage_unauthorized",
        "principal", principal,
    )
    dataApiLogger.warn(
        "unauthorized nopage attempt ignored: path={} user={} remote={}",
        request.path(),
        username ?: "<anonymous>",
        request.origin.remoteAddress,
    )
    return false
}

/**
 * Fetches a paginated list while applying itemized read limits: normal pagination reserves the
 * requested page size before reading, while an admin `nopage` request resolves first and charges
 * the actual full-list cardinality (still subject to the same buckets).
 */
private suspend inline fun <T, R> ApplicationCall.fetchPaginatedList(
    rateLimits: BulkRateLimitService,
    pagination: PaginationSpecifier<T>?,
    crossinline sizeOf: (R) -> Int,
    crossinline fetch: suspend (PaginationSpecifier<T>?) -> R,
): R {
    if (pagination == null) {
        val all = fetch(null)
        consumeDataReadRateLimit(rateLimits, sizeOf(all))
        return all
    }
    return withDataReadRateLimit(rateLimits, pagination.limit, costOf = sizeOf) {
        fetch(pagination)
    }
}

@Suppress("PropertyName")
@Resource("data")
internal class DataRoute {
    @Resource("compounds")
    internal class Compounds(val parent: DataRoute) {
        @Resource("{_compound}")
        internal class Name(val parent: Compounds, val _compound: UrlString) {
            val compound: CompoundBase
                get() = CompoundBase(_compound.value)

            @Resource("{_variant}")
            internal class Variant(val parent: Name, val _variant: UrlString) {
                val variant: String
                    get() = _variant.value.takeIf { it != "-" } ?: ""
            }
        }
    }

    /**
     * Paginated variant of [Compounds] used only by the GET endpoint that lists compound names.
     * Keeping pagination on a dedicated resource prevents `from`/`limit` from being exposed on
     * every nested data route.
     */
    @Resource("compounds")
    internal class CompoundsList(
        val parent: DataRoute,
        val from: CompoundBase? = null,
        val limit: Int? = null,
        val nopage: String? = null,
    )

    /**
     * Paginated variant of [Compounds.Name] used only by the GET endpoint that lists variants.
     */
    @Resource("{_compound}")
    internal class CompoundVariantsList(
        val parent: Compounds,
        val _compound: UrlString,
        val from: String? = null,
        val limit: Int? = null,
        val nopage: String? = null,
    ) {
        val compound: CompoundBase
            get() = CompoundBase(_compound.value)
    }

    @Resource("blends")
    internal class Blends(val parent: DataRoute) {
        @Resource("{_blend}")
        internal class Name(val parent: Blends, val _blend: UrlString) {
            val blend: BlendName
                get() = BlendName(_blend.value)
        }
    }

    /** Paginated variant of [Blends] used only by the GET endpoint that lists blend names. */
    @Resource("blends")
    internal class BlendsList(
        val parent: DataRoute,
        val from: BlendName? = null,
        val limit: Int? = null,
        val nopage: String? = null,
    )

    @Resource("frequencies")
    internal class Frequencies(val parent: DataRoute) {
        @Resource("{_frequency}")
        internal class Name(val parent: Frequencies, val _frequency: UrlString) {
            val frequency: FrequencyName
                get() = FrequencyName(_frequency.value)
        }
    }

    /** Paginated variant of [Frequencies] used only by the GET endpoint that lists frequency names. */
    @Resource("frequencies")
    internal class FrequenciesList(
        val parent: DataRoute,
        val from: FrequencyName? = null,
        val limit: Int? = null,
        val nopage: String? = null,
    )

    @Resource("frequencies.w")
    internal class FrequenciesWithWeights(val parent: DataRoute)

    @Resource("transformers")
    internal class Transformers(val parent: DataRoute) {
        @Resource("names")
        internal class Names(val parent: Transformers) {
            @Resource("{_transformer}")
            internal class Name(val parent: Names, val _transformer: UrlString) {
                val transformer: String
                    get() = _transformer.value
            }
        }
        @Resource("frequencies")
        internal class Frequencies(val parent: Transformers) {
            @Resource("{_transformerFreq}")
            internal class Name(val parent: Frequencies, val _transformerFreq: UrlString) {
                val transformerFreq: FrequencyName
                    get() = FrequencyName(_transformerFreq.value)
            }
        }
    }
}



internal fun Route.configureDataRoutes() {
    val dataController: DataController by dependencies
    val limits: AppConfig.Http.Limits by dependencies
    val rateLimits: BulkRateLimitService by dependencies
    val meterRegistry: MeterRegistry? by dependencies
    authenticatedAsAdmin {
        post<DataRoute, Data, Unit> { _, newData ->
            val items = newData.compounds.size + newData.blends.size + newData.frequencies.size
            if (call.consumeBulkRateLimit(rateLimits, items)) {
                requireOperationSucceeded { dataController.putEntries(newData) }
            }
        }
        delete<DataRoute, Unit> {
            if (call.consumeBulkRateLimit(rateLimits, dataController.countEntries())) {
                requireOperationSucceeded { dataController.clearEntries() }
            }
        }
    }

    authenticate(optional = true) {
        get<DataRoute.CompoundsList, List<CompoundBase>> { params ->
            val noPage = call.noPageEnabled(params.nopage.toTruthy(), meterRegistry)
            val pagination = paginationSpecifier(
                params.from,
                params.limit,
                limits.maxPageSize,
                noPage,
            )
            val names = call.fetchPaginatedList(rateLimits, pagination, sizeOf = { it.size }) {
                dataController.getCompoundNames(it)
            }
            names.list
        }
    }
    authenticatedAsAdmin {
        post<DataRoute.Compounds, Map<CompoundName, CompoundInfo>, Unit> { _, insertMap ->
            if (call.consumeBulkRateLimit(rateLimits, insertMap.size)) {
                requireOperationSucceeded {
                    dataController.putEntries(Data(compounds = insertMap))
                }
            }
        }
        patch<DataRoute.Compounds, Map<CompoundName, ProxyMap<CompoundInfo>>, Unit> { _, deltaMap ->
            if (call.consumeBulkRateLimit(rateLimits, deltaMap.size)) {
                requireOperationSucceeded {
                    dataController.updateCompounds(deltaMap)
                }
            }
        }
        delete<DataRoute.Compounds, Unit> { _ ->
            if (call.consumeBulkRateLimit(rateLimits, dataController.countCompounds())) {
                requireOperationSucceeded {
                    dataController.removeEntries(cNames = DataController.DELETE_ALL_COMPOUNDS)
                }
            }
        }
    }
    authenticate(optional = true) {
        get<DataRoute.CompoundVariantsList, List<String>> { params ->
            val noPage = call.noPageEnabled(params.nopage.toTruthy(), meterRegistry)
            val pagination = paginationSpecifier(
                params.from,
                params.limit,
                limits.maxPageSize,
                noPage,
            )
            val names = call.fetchPaginatedList(rateLimits, pagination, sizeOf = { it.size }) {
                dataController.getVariantsForCompound(params.compound, it)
            }
            names.list
        }
    }
    authenticatedAsAdmin {
        post<DataRoute.Compounds.Name, Map<String, CompoundInfo>, Unit> { params, insertMap ->
            if (call.consumeBulkRateLimit(rateLimits, insertMap.size)) {
                requireOperationSucceeded {
                    dataController.putEntries(
                        Data(compounds = insertMap.mapKeys { (variant, _) ->
                            CompoundName(params.compound, variant)
                        })
                    )
                }
            }
        }
        delete<DataRoute.Compounds.Name, Unit> { params ->
            if (call.consumeBulkRateLimit(rateLimits, dataController.countCompoundVariants(params.compound))) {
                val cn = CompoundName.selectAllVariants(params.compound)
                checkedDelete(cn) {
                    dataController.removeEntries(cNames = oneOf(cn))
                }
            }
        }
    }
    get<DataRoute.Compounds.Name.Variant, CompoundInfo> { params ->
        call.withDataReadRateLimit(rateLimits, 1, { 1 }) {
            val cn = CompoundName(params.parent.compound, params.variant)
            val data = remapResolutionFailure { dataController.resolveNames(cNames = oneOf(cn)) }
            val info = data.compounds
            check(info.size == 1)
            info.values.first()
        }
    }
    authenticatedAsAdmin {
        put<DataRoute.Compounds.Name.Variant, CompoundInfo, Unit> { params, info ->
            val cn = CompoundName(params.parent.compound, params.variant)
            requireOperationSucceeded {
                dataController.putEntries(Data(compounds = mapOf(cn to info)))
            }
        }
        patch<DataRoute.Compounds.Name.Variant, ProxyMap<CompoundInfo>, Unit> { params, delta ->
            val cn = CompoundName(params.parent.compound, params.variant)
            checkedDelete(cn) {
                dataController.updateCompounds(mapOf(cn to delta))
            }
        }
        delete<DataRoute.Compounds.Name.Variant, Unit> { params ->
            val cn = CompoundName(params.parent.compound, params.variant)
            checkedDelete(cn) {
                dataController.removeEntries(cNames = oneOf(cn))
            }
        }
    }

    authenticate(optional = true) {
        get<DataRoute.BlendsList, List<BlendName>> { params ->
            val noPage = call.noPageEnabled(params.nopage.toTruthy(), meterRegistry)
            val pagination = paginationSpecifier(
                params.from,
                params.limit,
                limits.maxPageSize,
                noPage,
            )
            val names = call.fetchPaginatedList(rateLimits, pagination, sizeOf = { it.size }) {
                dataController.getBlendNames(it)
            }
            names.list
        }
    }
    authenticatedAsAdmin {
        post<DataRoute.Blends, Map<BlendName, BlendValue>, Unit> { _, insertMap ->
            if (call.consumeBulkRateLimit(rateLimits, insertMap.size)) {
                requireOperationSucceeded {
                    dataController.putEntries(Data(blends = insertMap))
                }
            }
        }
        delete<DataRoute.Blends, Unit> { _ ->
            if (call.consumeBulkRateLimit(rateLimits, dataController.countBlends())) {
                requireOperationSucceeded {
                    dataController.removeEntries(bNames = DataController.DELETE_ALL_BLENDS)
                }
            }
        }
    }
    get<DataRoute.Blends.Name, BlendValue> { params ->
        call.withDataReadRateLimit(rateLimits, 1, { 1 }) {
            val data = remapResolutionFailure {
                dataController.resolveNames(
                    cNames = DONT_EXPAND_BLEND_COMPOUNDS,
                    bNames = listOf(params.blend).assertIsSortedSet()
                )
            }
            val info = data.blends
            check(info.size == 1)
            info.values.first()
        }
    }
    authenticatedAsAdmin {
        put<DataRoute.Blends.Name, BlendValue, Unit> { params, vals ->
            requireOperationSucceeded {
                dataController.putEntries(Data(blends = mapOf(params.blend to vals)))
            }
        }
        delete<DataRoute.Blends.Name, Unit> { params ->
            checkedDelete(params.blend) {
                dataController.removeEntries(bNames = oneOf(params.blend))
            }
        }
    }
    authenticate(optional = true) {
        get<DataRoute.FrequenciesList, List<FrequencyName>> { route ->
            val noPage = call.noPageEnabled(route.nopage.toTruthy(), meterRegistry)
            val pagination = paginationSpecifier(
                route.from,
                route.limit,
                limits.maxPageSize,
                noPage,
            )
            val names = call.fetchPaginatedList(rateLimits, pagination, sizeOf = { it.size }) {
                dataController.getFrequencyNames(it)
            }
            names.list
        }
    }
    authenticatedAsAdmin {
        post<DataRoute.Frequencies, Map<FrequencyName, FrequencyValue>, Unit> { _, insertMap ->
            if (call.consumeBulkRateLimit(rateLimits, insertMap.size)) {
                requireOperationSucceeded {
                    dataController.putEntries(Data(frequencies = insertMap))
                }
            }
        }
        delete<DataRoute.Frequencies, Unit> { _ ->
            if (call.consumeBulkRateLimit(rateLimits, dataController.countFrequencies())) {
                requireOperationSucceeded {
                    dataController.removeEntries(fNames = DataController.DELETE_ALL_FREQUENCIES)
                }
            }
        }
    }
    get<DataRoute.Frequencies.Name, FrequencyValue> { params ->
        call.withDataReadRateLimit(rateLimits, 1, { 1 }) {
            val data = remapResolutionFailure {
                dataController.resolveNames(fNames = oneOf(params.frequency))
            }
            val info = data.frequencies
            check(info.size == 1)
            info.values.first()
        }
    }
    authenticatedAsAdmin {
        put<DataRoute.Frequencies.Name, FrequencyValue, Unit> { params, vals ->
            requireOperationSucceeded {
                dataController.putEntries(Data(frequencies = mapOf(params.frequency to vals)))
            }
        }
        delete<DataRoute.Frequencies.Name, Unit> { params ->
            checkedDelete(params.frequency) {
                dataController.removeEntries(fNames = oneOf(params.frequency))
            }
        }
    }
    get<DataRoute.FrequenciesWithWeights, Map<FrequencyName, Duration>> { _ ->
        // no pagination because we're not sorting by name
        val names = dataController.getFrequencyNames()
        call.withDataReadRateLimit(rateLimits, names.size, Map<FrequencyName, Duration>::size) {
            dataController.resolveNames(fNames = names)
                .frequencies
                .asSequence()
                .map { (k, v) -> k to v.totalTime }
                .sortedBy { (_, v) -> v }
                .toMap()
        }
    }
    get<DataRoute.Transformers.Names, List<String>> { _ ->
        val names = getTransformersInfo().keys.toMutableList().apply { sort() }
        call.withDataReadRateLimit(rateLimits, names.size, List<String>::size) { names }
    }
    get<DataRoute.Transformers.Names.Name, TransformerInfo> { params ->
        call.withDataReadRateLimit(rateLimits, 1, { 1 }) {
            val t = params.transformer
            getTransformersInfo()[t]
                ?: throwMissing("transformer name", t)()
        }
    }
    get<DataRoute.Transformers.Frequencies, List<FrequencyName>> { _ ->
        val names = TRANSFORMER_FREQ_INFO.keys.toMutableList().apply { sort() }
        call.withDataReadRateLimit(rateLimits, names.size, List<FrequencyName>::size) { names }
    }
    get<DataRoute.Transformers.Frequencies.Name, String> { param ->
        call.withDataReadRateLimit(rateLimits, 1, { 1 }) {
            val t = param.transformerFreq
            TRANSFORMER_FREQ_INFO[t]
                ?: throwMissing("transformer frequency", t.value)()
        }
    }
}

private inline fun requireOperationSucceeded(block: () -> Boolean) =
    require(remapUOE(block)) {
        "operation failed"
    }

private inline fun checkedDelete(name: Any, block: () -> Boolean) {
    if (!remapUOE(block))
        throw NoSuchElementException("$name not found")
}


// remap IAE when message starts with "unresolved " to NSEE so get desired exception type
@Throws(NoSuchElementException::class)
private inline fun <R> remapResolutionFailure(block: () -> R) =
    try {
        block()
    } catch (e: IllegalArgumentException) {
        if (e.message?.startsWith(DataController.UNRESOLVED) == true) {
            val msg = e.message!!.substring(DataController.UNRESOLVED.length)
            throw NoSuchElementException(msg, e.cause)
        }
        throw e
    }

// Ktor throws a UOE when deserialization fails so we need to remap to a more specific failure to trigger 403 handler
@Throws(AccessException::class)
private inline fun <R> remapUOE(block: () -> R) =
    try {
        block()
    } catch (e: UnsupportedOperationException) {
        throw AccessException(e.message, e.cause)
    }

/** Thrower supplier for saving exception messages. */
private fun throwMissing(cat: String, name: String): () -> Nothing =
    { throw NoSuchElementException("for $cat $name") }

