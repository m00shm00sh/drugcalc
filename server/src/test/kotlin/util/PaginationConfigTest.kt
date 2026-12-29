package com.moshy.drugcalc.server.util

import com.moshy.drugcalc.calc.datacontroller.PaginationSpecifier
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class PaginationConfigTest {
    @Test
    fun `maxPageSize defaults and rejects out-of-range values`() {
        assertEquals(PaginationSpecifier.DEFAULT_MAX_LIMIT, AppConfig.Http.Limits().maxPageSize)
        assertThrows<IllegalArgumentException> { AppConfig.Http.Limits(maxPageSize = 0) }
        assertThrows<IllegalArgumentException> { AppConfig.Http.Limits(maxPageSize = -1) }
        assertThrows<IllegalArgumentException> {
            AppConfig.Http.Limits(maxPageSize = PaginationSpecifier.MAX_LIMIT + 1)
        }
        assertEquals(
            PaginationSpecifier.MAX_LIMIT,
            AppConfig.Http.Limits(maxPageSize = PaginationSpecifier.MAX_LIMIT).maxPageSize,
        )
    }

    @Test
    fun `data read limits must cover maxPageSize`() {
        assertThrows<IllegalArgumentException> {
            AppConfig.Http.Limits(
                maxPageSize = 10,
                dataReadRateLimit = AppConfig.Http.Limits.RateLimit(9),
            )
        }
        assertThrows<IllegalArgumentException> {
            AppConfig.Http.Limits(
                maxPageSize = 10,
                globalDataReadRateLimit = AppConfig.Http.Limits.RateLimit(9),
            )
        }
        assertEquals(
            10,
            AppConfig.Http.Limits(
                maxPageSize = 10,
                dataReadRateLimit = AppConfig.Http.Limits.RateLimit(10),
                globalDataReadRateLimit = AppConfig.Http.Limits.RateLimit(10),
            ).dataReadRateLimit.num,
        )
    }

    @Test
    fun `config loading fails when maxPageSize exceeds hard ceiling`() {
        assertThrows<Exception> {
            AppConfig.config(
                arrayOf("-Dhttp.limits.maxPageSize=${PaginationSpecifier.MAX_LIMIT + 1}")
            )
        }
        assertEquals(
            2000,
            AppConfig.config(arrayOf("-Dhttp.limits.maxPageSize=2000")).http.limits.maxPageSize,
        )
    }
}
