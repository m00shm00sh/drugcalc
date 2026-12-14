package com.moshy.drugcalc.db.jooq

import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType

/** Call a stored function that returns a single boolean on an already-selected context.
 *
 * Used inside a [AsyncJooq.suspendedBlockingTransaction] block, where the blocking call must stay
 * on the transaction coroutine's dispatcher.
 */
internal fun callBooleanFunction(ctx: DSLContext, name: String, vararg args: Field<*>): Boolean =
    ctx.select(DSL.function(name, SQLDataType.BOOLEAN, *args))
        .fetchSingle()
        .value1() ?: false

/** Call a stored function that returns a single boolean. */
internal suspend fun AsyncJooq.callBooleanFunction(name: String, vararg args: Field<*>): Boolean =
    dsl {
        select(DSL.function(name, SQLDataType.BOOLEAN, *args))
    }.suspendedBlockingFetch {
        fetchSingle().value1() ?: false
    }
