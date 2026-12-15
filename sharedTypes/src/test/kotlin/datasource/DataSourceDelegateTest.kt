package com.moshy.drugcalc.types.datasource

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

internal class DataSourceDelegateTest {
    @Test
    fun `delegates are AutoCloseable and close forwards to backing source`() {
        var closed = false
        val backing = Proxy.newProxyInstance(
            DataSourceDelegate::class.java.classLoader,
            arrayOf(DrugCalcDataSource::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "close" -> closed = true
                else -> error("unexpected method ${method.name}")
            }
            Unit
        } as DrugCalcDataSource

        val source: DataSourceDelegate = ReadonlyDataSourceDelegate(backing)
        assertTrue(AutoCloseable::class.java.isAssignableFrom(DataSourceDelegate::class.java))

        var used = false
        source.use {
            assertFalse(closed)
            used = true
        }

        assertTrue(used)
        assertTrue(closed)
    }
}
