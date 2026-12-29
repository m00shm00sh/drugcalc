package com.moshy.drugcalc.server.util

import com.moshy.drugcalc.calc.calc.Evaluator
import com.moshy.drugcalc.types.datasource.DBConfig
import com.moshy.drugcalc.calc.datacontroller.*
import com.sksamuel.hoplite.*
import kotlin.time.*

internal object AppConfig {

    data class DevFlags(
        val httpDevMode: Boolean = false,
        val allowDbClear: Boolean = false,
        val sendStackTrace: Boolean = false,
        val dumpCausesToLog: Boolean = false,
        val enableTestonlyEndpoints: Boolean = false,
        val allowEmptyDb: Boolean = false,
    )

    data class Jwt(
        val audience: String = "dc",
        val issuer: String = "http://dc-app:mem/",
        val realm: String = "v0-inMemory",
        val secret: Secret = Secret(generateRandomSecret()),
        val timeout: Duration = 1.toDuration(DurationUnit.HOURS)
    )

    data class Http(
        val limits: Limits = Limits(),
        val bind: List<Bind> = emptyList(),
    ) {
        data class Limits(
            val requestBodyLimit: Long = (1L shl 20), // 1 MiB
            // shared across all clients; protects the server as a whole
            val globalRateLimit: RateLimit = RateLimit(num = 1000),
            // applied per client; keeps one client from starving the rest
            val clientRateLimit: RateLimit = RateLimit(num = 10),
            // itemized per-client limit for GET /api/data/** responses
            val dataReadRateLimit: RateLimit = RateLimit(num = PaginationSpecifier.MAX_LIMIT),
            // shared itemized limit across all clients reading data
            val globalDataReadRateLimit: RateLimit = RateLimit(num = 100_000),
            // effective upper bound for paginated list responses
            val maxPageSize: Int = PaginationSpecifier.DEFAULT_MAX_LIMIT,
            // dedicated per-client limit for the login endpoint
            val loginRateLimit: RateLimit = RateLimit(num = 10, time = 1.toDuration(DurationUnit.MINUTES)),
        ) {
            init {
                require(maxPageSize > 0) { "maxPageSize must be positive" }
                require(maxPageSize <= PaginationSpecifier.MAX_LIMIT) {
                    "maxPageSize must be at most ${PaginationSpecifier.MAX_LIMIT}"
                }
                require(dataReadRateLimit.num >= maxPageSize) {
                    "dataReadRateLimit must be at least maxPageSize"
                }
                require(globalDataReadRateLimit.num >= maxPageSize) {
                    "globalDataReadRateLimit must be at least maxPageSize"
                }
            }
            data class RateLimit(
                val num: Int,
                val time: Duration = 1.toDuration(DurationUnit.SECONDS),
            ) {
                init {
                    require(num > 0) { "rate limit must be positive" }
                    require(time > Duration.ZERO) { "rate limit time must be positive" }
                }
            }
        }
        data class Bind(
            val host: String,
            val port: Int = 0,
        ) {
            init {
                require(port > 0) {
                    "port must be specified"
                }
            }
        }
    }

    data class Metrics(
        val enabled: Boolean = false,
        val ipWhitelist: List<String> = listOf("127.0.0.1", "::1"),
    )

    data class LoginThrottle(
        val maxFailures: Int = 5,
        val failureWindow: Duration = 15.toDuration(DurationUnit.MINUTES),
        val lockout: Duration = 15.toDuration(DurationUnit.MINUTES),
        val maxTrackedUsernames: Int = 10_000,
    ) {
        init {
            require(maxFailures > 0) { "maxFailures must be positive" }
            require(failureWindow > Duration.ZERO) { "failureWindow must be positive" }
            require(lockout > Duration.ZERO) { "lockout must be positive" }
            require(maxTrackedUsernames > 0) { "maxTrackedUsernames must be positive" }
        }
    }

    data class App(
        val flags: DevFlags = DevFlags(),
        val evaluator: Evaluator.Config = Evaluator.Config(),
        val db: DBConfig,
        val datacontroller: DataController.Config = DataController.Config(),
        val http: Http,
        val jwt: Jwt,
        val metrics: Metrics = Metrics(),
        val loginThrottle: LoginThrottle = LoginThrottle(),
    )

	/* In Hoplite v3:
	 * Matching config keys against each implementation is deprecated, because the result can be
	 * unexpected when multiple config sources, for example config files and environment variables,
	 * are merged. Calling `withExplicitSealedTypes()` on the `ConfigLoaderBuilder` instead
	 * requires the config to name the implementation of each sealed type explicitly, and loading
	 * fails if it doesn't.
	 */
    @OptIn(ExperimentalHoplite::class)
    fun config(args: Array<String>) =
        ConfigLoaderBuilder.default()
            .addCommandLineSource(args, prefix = "-D")
            .addResourceSource("/application.conf")
            .addFileSource("application.conf", optional = true)
            .withExplicitSealedTypes()
            .build()
            .loadConfigOrThrow<App>()
}
