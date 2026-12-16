
package com.moshy.drugcalc.db
import com.moshy.drugcalc.common.PreferredIODispatcher
import com.moshy.drugcalc.db.generated.tables.references.*
import com.moshy.drugcalc.db.jooq.*
import com.moshy.drugcalc.types.datasource.DrugCalcDataSource
import com.moshy.drugcalc.types.dataentry.*
import com.moshy.drugcalc.types.login.StoredUser
import com.moshy.drugcalc.types.login.User

import com.moshy.ProxyMap
import com.moshy.containers.*
import com.zaxxer.hikari.*
import io.micrometer.core.instrument.MeterRegistry
import kotlin.time.Instant
import kotlinx.coroutines.*
import org.jooq.*
import org.jooq.impl.*

/** Delegate for abstracting away database connection implementation from database operations.
 *
 * An implementation may have something like
 * ```
 * class FooDelegate(private val db: FooDatabase): DataSourceDelegate {
 *     [...]
 *     override suspend fun OP(...): ... =
 *         db.OP(...)
 *  }
 *  ```
 */
internal class JooqDataSource(
    private val dataSource: HikariDataSource,
    meterRegistry: MeterRegistry? = null,
) : DrugCalcDataSource {
    private val aJooq =
        PreferredIODispatcher().let { ioDisp ->
            AsyncJooq(
                DSL.using(
                    DefaultConfiguration().apply {
                        set(DataSourceConnectionProvider(dataSource))
                        set(inferDialectFromJdbcUrl(dataSource))
                        set(ExecutorProvider(ioDisp::asExecutor))
                    }
                ),
                ioDisp + CoroutineName("Jooq-SuspendIO"),
                meterRegistry,
            )
        }

    override suspend fun getCompoundNames(): ListAsSortedSet<CompoundBase> =
        aJooq.op("getCompoundNames") {
            getNames(COMPOUNDS, null, COMPOUNDS.NAME)
                { (c) -> CompoundBase(c) }
        }

    override suspend fun getVariantsForCompound(forName: CompoundBase): ListAsSortedSet<String>? =
        aJooq.op("getVariantsForCompound") {
            val names = getNames(
                COMPOUNDS, COMPOUNDS.NAME.eq(forName.value),
                COMPOUNDS.VARIANT
            ) { (v) -> v }
            when {
                names.isEmpty() -> null
                names == listOf("") -> emptyList<String>().assertIsSortedSet()
                else -> names
            }
        }

    override suspend fun getCompounds(names: Collection<CompoundName>): Map<CompoundName, CompoundInfo> =
        aJooq.op("getCompounds") { getCompounds(names) }

    override suspend fun updateCompounds(compounds: Map<CompoundName, ProxyMap<CompoundInfo>>): Boolean =
        aJooq.op("updateCompounds") { updateCompounds(compounds) }

    override suspend fun getBlendNames(): ListAsSortedSet<BlendName> =
        aJooq.op("getBlendNames") {
            getNames(BLENDS, null, BLENDS.NAME)
                { (b) -> BlendName(b) }
        }

    override suspend fun getBlends(names: Collection<BlendName>): Map<BlendName, BlendValue> =
        aJooq.op("getBlends") { getBlends(names) }

    override suspend fun getFrequencyNames(): ListAsSortedSet<FrequencyName> =
        aJooq.op("getFrequencyNames") {
            getNames(FREQUENCIES, null, FREQUENCIES.NAME)
                { (f) -> FrequencyName(f) }
        }

    override suspend fun getFrequencies(names: Collection<FrequencyName>): Map<FrequencyName, FrequencyValue> =
        aJooq.op("getFrequencies") { getFrequencies(names) }

    override suspend fun putBulk(
        compounds: Map<CompoundName, CompoundInfo>,
        blends: Map<BlendName, BlendValue>,
        frequencies: Map<FrequencyName, FrequencyValue>
    ): Boolean = aJooq.op("putBulk") { putBulk(compounds, blends, frequencies) }

    override suspend fun deleteBulk(
        compounds: Collection<CompoundName>,
        blends: Collection<BlendName>,
        frequencies: Collection<FrequencyName>
    ): Boolean = aJooq.op("deleteBulk") { deleteBulk(compounds, blends, frequencies) }

    override suspend fun isDbEmpty(): Boolean =
        aJooq.op("isDbEmpty") { isDbEmpty() }

    override suspend fun getCompoundNamesCreatedOrUpdatedAfterTimestamp(
        timestamp: Instant
    ): ListAsSortedSet<CompoundName> =
        aJooq.op("getCompoundNamesCreatedOrUpdatedAfterTimestamp") {
            getNamesCreatedOrUpdatedAfterTimestamp(
                timestamp,
                COMPOUNDS, COMPOUNDS.CREATED, COMPOUNDS.UPDATED, COMPOUNDS.NAME, COMPOUNDS.VARIANT
            )
                { (c, v) -> CompoundName(CompoundBase(c), v) }
        }

    override suspend fun getBlendNamesCreatedOrUpdatedAfterTimestamp(timestamp: Instant): ListAsSortedSet<BlendName> =
        aJooq.op("getBlendNamesCreatedOrUpdatedAfterTimestamp") {
            getNamesCreatedOrUpdatedAfterTimestamp(
                timestamp,
                BLENDS, BLENDS.CREATED, BLENDS.UPDATED, BLENDS.NAME
            )
                { (b) -> BlendName(b) }
        }

    override suspend fun getFrequencyNamesCreatedOrUpdatedAfterTimestamp(
        timestamp: Instant
    ): ListAsSortedSet<FrequencyName> =
        aJooq.op("getFrequencyNamesCreatedOrUpdatedAfterTimestamp") {
            getNamesCreatedOrUpdatedAfterTimestamp(
                timestamp,
                FREQUENCIES, FREQUENCIES.CREATED, FREQUENCIES.UPDATED, FREQUENCIES.NAME
            )
                { (f) -> FrequencyName(f) }
        }

    override suspend fun getUser(name: String): User? =
        aJooq.op("getUser") { getUser(name) }

    override suspend fun getUserCredentials(name: String): StoredUser? =
        aJooq.op("getUserCredentials") { getUserCredentials(name) }

    override suspend fun putUser(user: StoredUser): Boolean =
        aJooq.op("putUser") { putUser(user) }

    override fun close() {
        dataSource.close()
    }
}

private fun inferDialectFromJdbcUrl(hikariConfig: HikariConfig) =
    hikariConfig.jdbcUrl.run {
        when {
            /* Other DB engines are supported by Jooq but may require changing the DDL in the migration scripts, which
             * is undesirable.
             * It is not a design priority to support R2DBC.
             */
            startsWith("jdbc:postgres") -> SQLDialect.POSTGRES
            else -> throw IllegalArgumentException("unexpected jdbc url $this")
        }
    }
