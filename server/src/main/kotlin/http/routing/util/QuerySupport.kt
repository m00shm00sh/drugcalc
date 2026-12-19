package com.moshy.drugcalc.server.http.routing.util

import com.moshy.drugcalc.calc.datacontroller.PaginationSpecifier

/** Build a pagination specifier for a list query.
 *
 * Returns null when [noPage] is true, disabling pagination for that request.
 * Otherwise validates [limit] against [maxLimit] (even when [from] is absent) and defaults
 * to [PaginationSpecifier.DEFAULT_LIMIT] clamped to [maxLimit] when omitted.
 */
internal fun <T : Any> paginationSpecifier(
    from: T?,
    limit: Int?,
    maxLimit: Int,
    noPage: Boolean = false,
): PaginationSpecifier<T>? {
    if (noPage)
        return null
    require(maxLimit in 1..PaginationSpecifier.MAX_LIMIT) {
        "maxPageSize must be in 1..${PaginationSpecifier.MAX_LIMIT}"
    }
    val effectiveLimit = if (limit == null) {
        minOf(PaginationSpecifier.DEFAULT_LIMIT, maxLimit)
    } else {
        require(limit > 0) { "limit must be positive" }
        require(limit <= maxLimit) { "limit must be at most $maxLimit" }
        limit
    }
    return PaginationSpecifier(
        limit = effectiveLimit,
        seekAfter = from,
        direction = PaginationSpecifier.Direction.AFTER,
    )
}
