package com.moshy.drugcalc.server.http

import com.moshy.drugcalc.calc.calc.Evaluator
import com.moshy.drugcalc.calc.datacontroller.DataController
import com.moshy.drugcalc.dbtest.getTestingDataSource
import com.moshy.drugcalc.server.http.user.PasswordHasher
import com.moshy.drugcalc.server.http.user.UserService
import com.moshy.drugcalc.server.http.util.Sha256PasswordHasher
import com.moshy.drugcalc.server.io.JsonWithLenientIsoDuration
import com.moshy.drugcalc.server.util.AppConfig
import com.moshy.drugcalc.types.calccommand.CalcLimits
import com.moshy.drugcalc.types.datasource.DBConfig
import com.moshy.drugcalc.types.datasource.DataSourceDelegate
import com.moshy.drugcalc.types.datasource.DrugCalcDataSource
import com.moshy.drugcalc.types.datasource.UserDataSource
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.plugins.di.provide
import io.ktor.server.plugins.di.resolve
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean

internal class DependencyInjectionTest {
    @Test
    fun `config, services and serializer are singletons`() {
        val source = CloseTrackingDataSource(getTestingDataSource(), AtomicBoolean())
        val config = testConfig()
        testApplication {
            application {
                configureModule(config) {
                    provide<DrugCalcDataSource> { source }
                    provide<PasswordHasher> { Sha256PasswordHasher() }
                }
            }
            startApplication()

            val dependencies = application.dependencies
            assertSame(config, dependencies.resolve<AppConfig.App>())
            assertSame(config.flags, dependencies.resolve<AppConfig.DevFlags>())
            assertSame(config.http.limits, dependencies.resolve<AppConfig.Http.Limits>())
            assertSame(config.jwt, dependencies.resolve<AppConfig.Jwt>())
            assertSame(CalcLimits.DEFAULT, dependencies.resolve<CalcLimits>())
            assertSame(CalcLimits.DEFAULT, dependencies.resolve<CalcLimits>())

            val json = dependencies.resolve<Json>()
            assertSame(JsonWithLenientIsoDuration, json)
            assertSame(json, dependencies.resolve<Json>())

            val userService = dependencies.resolve<UserService>()
            assertSame(userService, dependencies.resolve<UserService>())
            val dataController = dependencies.resolve<DataController>()
            assertSame(dataController, dependencies.resolve<DataController>())
            val evaluator = dependencies.resolve<Evaluator>()
            assertSame(evaluator, dependencies.resolve<Evaluator>())

            assertSame(source, dependencies.resolve<DrugCalcDataSource>())
            assertSame(source, dependencies.resolve<DataSourceDelegate>())
            assertSame(source, dependencies.resolve<UserDataSource>())
        }
    }

    @Test
    fun `database data source is closed when application stops`() {
        val closed = AtomicBoolean(false)
        val source = CloseTrackingDataSource(getTestingDataSource(), closed)

        testApplication {
            application {
                configureModule(testConfig()) {
                    provide<DrugCalcDataSource> { source }
                    provide<PasswordHasher> { Sha256PasswordHasher() }
                }
            }
            startApplication()
            assertFalse(closed.get())
        }

        assertTrue(closed.get())
    }

    private fun testConfig() = AppConfig.App(
        db = DBConfig("", ""),
        http = AppConfig.Http(),
        jwt = AppConfig.Jwt(audience = "-dctest-", issuer = "http://dc-app-test:mem/"),
    )

    private class CloseTrackingDataSource(
        private val delegate: DrugCalcDataSource,
        private val closed: AtomicBoolean,
    ) : DrugCalcDataSource by delegate {
        override fun close() {
            closed.set(true)
            delegate.close()
        }
    }
}
