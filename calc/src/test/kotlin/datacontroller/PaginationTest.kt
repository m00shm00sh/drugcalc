package com.moshy.drugcalc.calc.datacontroller

import com.moshy.containers.assertIsSortedSet
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows


class PaginationTest {
    @Test
    fun paginateList() {
        val data = listOf(1, 3, 5, 7, 9).assertIsSortedSet()
        val p0 = data.paginateList(PaginationSpecifier(0, null, null))
        val p1 = data.paginateList(PaginationSpecifier(3, 1, PaginationSpecifier.Direction.AFTER))
        val p2 = data.paginateList(PaginationSpecifier(3, 4, PaginationSpecifier.Direction.AFTER))
        val p3 = data.paginateList(PaginationSpecifier(3, 7, PaginationSpecifier.Direction.BEFORE))
        val p4 = data.paginateList(PaginationSpecifier(3, 6, PaginationSpecifier.Direction.BEFORE))

        assertEquals(data, p0)
        assertEquals(listOf(3, 5, 7).assertIsSortedSet(), p1)
        assertEquals(listOf(5, 7, 9).assertIsSortedSet(), p2)
        assertEquals(listOf(1, 3, 5).assertIsSortedSet(), p3)
        assertEquals(listOf(1, 3, 5).assertIsSortedSet(), p4)
    }

    @Test
    fun `AFTER with null seekAfter starts at the beginning`() {
        val data = listOf(1, 3, 5).assertIsSortedSet()
        assertEquals(
            listOf(1, 3).assertIsSortedSet(),
            data.paginateList(PaginationSpecifier(2, null, PaginationSpecifier.Direction.AFTER)),
        )
    }

    @Test
    fun `pagination rejects limits outside the supported range`() {
        val after = PaginationSpecifier.Direction.AFTER
        assertThrows<IllegalArgumentException> { PaginationSpecifier(0, 1, after) }
        assertThrows<IllegalArgumentException> { PaginationSpecifier(-1, 1, after) }
        assertThrows<IllegalArgumentException> { PaginationSpecifier(PaginationSpecifier.MAX_LIMIT + 1, 1, after) }
        assertThrows<IllegalArgumentException> {
            PaginationSpecifier(Int.MAX_VALUE, 1, PaginationSpecifier.Direction.BEFORE)
        }
    }

    @Test
    fun `max limit clamps without overflow at both ends`() {
        val data = listOf(1, 3, 5, 7, 9).assertIsSortedSet()
        val max = PaginationSpecifier.MAX_LIMIT
        assertEquals(
            listOf(9).assertIsSortedSet(),
            data.paginateList(PaginationSpecifier(max, 7, PaginationSpecifier.Direction.AFTER)),
        )
        assertEquals(
            listOf(1, 3, 5, 7).assertIsSortedSet(),
            data.paginateList(PaginationSpecifier(max, 9, PaginationSpecifier.Direction.BEFORE)),
        )
        assertEquals(
            emptyList<Int>().assertIsSortedSet(),
            data.paginateList(PaginationSpecifier(max, 9, PaginationSpecifier.Direction.AFTER)),
        )
    }

    @Test
    fun `pagination around missing seek values clamps correctly`() {
        val data = listOf(1, 3, 7, 9).assertIsSortedSet()
        assertEquals(
            listOf(7, 9).assertIsSortedSet(),
            data.paginateList(PaginationSpecifier(2, 5, PaginationSpecifier.Direction.AFTER)),
        )
        assertEquals(
            listOf(1).assertIsSortedSet(),
            data.paginateList(PaginationSpecifier(1, 2, PaginationSpecifier.Direction.BEFORE)),
        )
        assertEquals(
            listOf(7, 9).assertIsSortedSet(),
            data.paginateList(PaginationSpecifier(2, 10, PaginationSpecifier.Direction.BEFORE)),
        )
        assertEquals(
            emptyList<Int>().assertIsSortedSet(),
            data.paginateList(PaginationSpecifier(5, 0, PaginationSpecifier.Direction.BEFORE)),
        )
    }
}
