package com.moshy.drugcalc.db.jooq

import com.moshy.drugcalc.common.metrics.recordDuration
import io.micrometer.core.instrument.MeterRegistry
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import org.jooq.*
import org.jooq.exception.DataAccessException
import org.jooq.exception.IntegrityConstraintViolationException
import org.jooq.kotlin.coroutines.transactionCoroutine
import java.sql.BatchUpdateException
import java.sql.SQLException

/** Ties a JOOQ [DSLContext] to a [CoroutineContext] that executes blocking IO. */
internal class AsyncJooq(
    private val dsl: DSLContext,
    private val ctx: CoroutineContext,
    private val meterRegistry: MeterRegistry? = null,
) {
    /** Suspend blocking operation with context onto current continuation.
     *
     * @see withContext
     */
    suspend fun <T : Record, R> ResultQuery<T>.suspendedBlockingFetch(block: ResultQuery<T>.() -> R): R {
        return withContext(ctx) {
            runInterruptible {
                block()
            }
        }
    }

    /** Do something with a [DSLContext] provided as receiver. */
    fun <R> dsl(block: DSLContext.() -> R): R =
        dsl.block()

    /** Suspend while running a blocking [block] against the transaction's [DSLContext].
     *
     * The block is synchronous so that the transaction coroutine does not have to switch
     * coroutine contexts in the middle of a JDBC transaction.
     */
    suspend fun <R> suspendedBlockingTransaction(block: (DSLContext) -> R): R =
        dsl.transactionCoroutine(ctx) { c ->
            runInterruptible { block(c.dsl()) }
        }

    /** Evaluate [block], translating SQL exceptions.
     * @throws IllegalArgumentException if executing the SQL statement caused an integrity constraint violation
     * @throws IllegalStateException if executing the SQL statement caused any other kind of error
     * @throws CancellationException if coroutine was cancelled or otherwise interrupted
     */
    suspend fun <R> op(operation: String, block: suspend AsyncJooq.() -> R): R =
        meterRegistry.recordDuration("drugcalc.db.operation", "operation", operation) {
            try {
                block()
            } catch (ex: DataAccessException) {
                throw translateJooqException(ex)
            }
        }
}

private fun translateJooqException(t: DataAccessException): Throwable {
    if (t is IntegrityConstraintViolationException)
        return IllegalArgumentException("Database exception: ${t.message}", t.cause)
    val cause = t.cause
    if (cause is BatchUpdateException) {
        val cause2 = cause.cause as? SQLException
        // SQLState class 23 = integrity constraint violation (standard SQL; PostgreSQL uses 23xxx)
        if (cause2?.sqlState?.startsWith("23") == true)
            return IllegalArgumentException("Database exception during bulk op: ${t.message}", t.cause)
    }
    return IllegalStateException("Database exception: ${t.message}", t.cause)
}
