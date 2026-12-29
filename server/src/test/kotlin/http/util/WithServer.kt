package com.moshy.drugcalc.server.http.util

import com.moshy.drugcalc.calc.calc.Evaluator
import com.moshy.drugcalc.calc.datacontroller.DataController
import com.moshy.drugcalc.server.http.configureModule
import com.moshy.drugcalc.server.http.user.UserService
import com.moshy.drugcalc.server.io.JsonWithLenientIsoDuration
import com.moshy.drugcalc.server.util.AppConfig
import com.moshy.drugcalc.types.calccommand.CalcLimits
import com.moshy.drugcalc.types.datasource.DBConfig
import com.moshy.drugcalc.calctest.DataControllerTestSupport
import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.plugins.di.provide
import io.ktor.server.testing.testApplication
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import java.util.EnumSet
import kotlin.time.Duration.Companion.hours

internal fun withServer(
    ro: EnumSet<DataControllerTestSupport.RoFlag>,
    // for reusing password within test class
    userService: UserService = defaultUserService(),
    // for optionally reusing jwt within test class
    jwtConfig: AppConfig.Jwt = defaultJwtConfig(),
    // for overriding limits (e.g. tight limits in tests)
    limits: AppConfig.Http.Limits = defaultTestLimits(),
    metrics: AppConfig.Metrics = AppConfig.Metrics(),
    loginThrottle: AppConfig.LoginThrottle = AppConfig.LoginThrottle(),
    flags: AppConfig.DevFlags = AppConfig.DevFlags(
        httpDevMode = true,
        sendStackTrace = true,
        enableTestonlyEndpoints = true,
    ),
    evaluatorConfig: Evaluator.Config = Evaluator.Config(),
    calcLimits: CalcLimits = CalcLimits.DEFAULT,
    meterRegistry: PrometheusMeterRegistry? = null,
    block: suspend HttpClient.() -> Unit
) = testApplication {
    val config = AppConfig.App(
        flags,
        db = UNUSED_DB_CONFIG,
        evaluator = evaluatorConfig,
        http = AppConfig.Http(limits = limits),
        jwt = jwtConfig,
        metrics = metrics,
        loginThrottle = loginThrottle,
    )
    application {
        configureModule(config) {
            if (meterRegistry != null)
                provide<PrometheusMeterRegistry> { meterRegistry }
            provide<CalcLimits> { calcLimits }
            provide<UserService> { userService }
            provide<DataController> { DataControllerTestSupport.newTestController(ro, meterRegistry) }
            provide<Evaluator> {
                Evaluator(config.evaluator, meterRegistry = meterRegistry, limits = calcLimits)
            }
        }
    }
    val client = createClient {
        install(ContentNegotiation) {
            json(JsonWithLenientIsoDuration)
        }
    }
    client.block()
}

internal fun defaultUserService() =
    UserService(InMemoryUserDataSource(), Sha256PasswordHasher())
internal fun defaultJwtConfig() = AppConfig.Jwt(audience = "-dctest-", issuer = "http://dc-app-test:mem/")

/* Rate limiting is global, so tests that do not exercise it need permissive limits;
 * otherwise routine request sequences (such as data API CRUD tests) get 429s.
 */
internal fun defaultTestLimits() = AppConfig.Http.Limits(
    globalRateLimit = AppConfig.Http.Limits.RateLimit(Int.MAX_VALUE, 1.hours),
    clientRateLimit = AppConfig.Http.Limits.RateLimit(Int.MAX_VALUE, 1.hours),
    loginRateLimit = AppConfig.Http.Limits.RateLimit(Int.MAX_VALUE, 1.hours),
    dataReadRateLimit = AppConfig.Http.Limits.RateLimit(Int.MAX_VALUE, 1.hours),
    globalDataReadRateLimit = AppConfig.Http.Limits.RateLimit(Int.MAX_VALUE, 1.hours),
)

private val UNUSED_DB_CONFIG = DBConfig("", "")
