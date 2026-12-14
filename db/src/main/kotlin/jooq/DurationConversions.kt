package com.moshy.drugcalc.db.jooq

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.toDuration

/* The Duration <-> Int converters are implementation details of the DB schema. Frequencies and
 * compounds both store whole seconds, but their checks are intentionally kept together here
 * instead of being duplicated per table.
 */

internal fun Duration.toWholeSeconds(): Int =
    toDouble(DurationUnit.SECONDS).run {
        require(floor(this) == ceil(this)) {
            "${this@toWholeSeconds} is not a multiple of seconds"
        }
        toInt()
    }

internal fun Int.toDuration(): Duration =
    toDuration(DurationUnit.SECONDS)
