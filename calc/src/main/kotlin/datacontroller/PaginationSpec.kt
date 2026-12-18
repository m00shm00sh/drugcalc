package com.moshy.drugcalc.calc.datacontroller

import com.moshy.containers.*
import kotlin.math.*

/** Specify a pagination clause with a limit of [seekAfter] and seek value of [seek] subject to [direction].
 *
 * 1. When [direction] is [Direction.AFTER], [seekAfter] is the last element of the previous page.
 * 2. When [direction] is [Direction.BEFORE], [seekAfter] is the first element of the next page.
 *
 * When [direction] is non-null, [limit] must be in `1..MAX_LIMIT`.
 * */
data class PaginationSpecifier<T>(
    val limit: Int = 20,
    val seekAfter: T? = null,
    val direction: Direction? = null
) {
    init {
        if (direction != null) {
            require(limit > 0) {
                "count must be positive"
            }
            require(limit <= MAX_LIMIT) {
                "count must be at most $MAX_LIMIT"
            }
        }
        require(!((direction != null) xor (seekAfter != null))) {
            "non-null direction must be tied with non-null seekAfter"
        }
    }

    enum class Direction {
        AFTER,
        BEFORE,
    }

    companion object {
        /** Maximum permitted page size for paginated queries. */
        const val MAX_LIMIT = 1000
    }
}

/** Returns a paginated slice view of a sorted list.
 *
 * @see PaginationSpecifier
 */
internal fun <E : Comparable<E>> ListAsSortedSet<E>.paginateList(
    paginationSpecifier: PaginationSpecifier<E>
): ListAsSortedSet<E> {
    fun clampedRange(start: Long, end: Long): Pair<Int, Int> {
        val max = size.toLong()
        val from = start.coerceIn(0L, max).toInt()
        val to = end.coerceIn(from.toLong(), max).toInt()
        return from to to
    }
    val l = list
    return when (paginationSpecifier.direction) {
        null ->
            // no sense in limit if direction doesn't exist
            l
        PaginationSpecifier.Direction.AFTER -> {
            val i = paginationSpecifier.seekAfter?.let { l.binarySearch(paginationSpecifier.seekAfter) } ?: -1
            val start = if (i >= 0) i.toLong() + 1 else -(i.toLong() + 1)
            val (from, to) = clampedRange(start, start + paginationSpecifier.limit)
            l.subList(from, to)
        }

        PaginationSpecifier.Direction.BEFORE -> {
            val i = paginationSpecifier.seekAfter?.let { l.binarySearch(paginationSpecifier.seekAfter) } ?: -1
            val end = if (i >= 0) i.toLong() else -(i.toLong() + 1)
            val (from, to) = clampedRange(end - paginationSpecifier.limit, end)
            l.subList(from, to)
        }
    }.assertIsSortedSet()
}
