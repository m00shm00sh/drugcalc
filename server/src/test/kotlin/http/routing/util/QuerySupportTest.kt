package com.moshy.drugcalc.server.http.routing.util

import com.moshy.drugcalc.calc.datacontroller.PaginationSpecifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class QuerySupportTest {
    @Test
    fun `nopage disables pagination and ignores other params`() {
        assertNull(paginationSpecifier("a", 10, maxLimit = 5, noPage = true))
        assertNull(paginationSpecifier(null, -1, maxLimit = 5, noPage = true))
    }

    @Test
    fun `default page size is clamped to maxLimit`() {
        val low = paginationSpecifier<String>(null, null, maxLimit = 5)!!
        assertEquals(5, low.limit)
        assertEquals(PaginationSpecifier.Direction.AFTER, low.direction)
        assertNull(low.seekAfter)

        val high = paginationSpecifier<String>(null, null, maxLimit = 100)!!
        assertEquals(PaginationSpecifier.DEFAULT_LIMIT, high.limit)
        assertEquals(PaginationSpecifier.Direction.AFTER, high.direction)
        assertNull(high.seekAfter)
    }

    @Test
    fun `limit is validated and applied even without from`() {
        val spec = paginationSpecifier<String>(null, 2, maxLimit = 5)!!
        assertEquals(2, spec.limit)
        assertEquals(PaginationSpecifier.Direction.AFTER, spec.direction)
        assertNull(spec.seekAfter)

        assertThrows<IllegalArgumentException> { paginationSpecifier<String>(null, 0, maxLimit = 5) }
        assertThrows<IllegalArgumentException> { paginationSpecifier<String>(null, -1, maxLimit = 5) }
        assertThrows<IllegalArgumentException> { paginationSpecifier<String>(null, 6, maxLimit = 5) }
    }

    @Test
    fun `from creates an AFTER seek and maxLimit is bounded`() {
        val spec = paginationSpecifier("a", 2, maxLimit = 5)!!
        assertEquals("a", spec.seekAfter)
        assertEquals(PaginationSpecifier.Direction.AFTER, spec.direction)

        assertThrows<IllegalArgumentException> { paginationSpecifier("a", 2, maxLimit = 0) }
        assertThrows<IllegalArgumentException> {
            paginationSpecifier("a", 2, maxLimit = PaginationSpecifier.MAX_LIMIT + 1)
        }
    }
}
