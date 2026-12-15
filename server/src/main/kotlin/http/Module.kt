package com.moshy.drugcalc.server.http

import com.moshy.drugcalc.calc.calc.Evaluator
import com.moshy.drugcalc.calc.datacontroller.DataController
import com.moshy.drugcalc.db.*
import com.moshy.drugcalc.server.http.plugins.*
import com.moshy.drugcalc.server.http.routing.configureApiRoutes
import com.moshy.drugcalc.server.http.user.*
import com.moshy.drugcalc.server.io.JsonWithLenientIsoDuration
import com.moshy.drugcalc.server.util.*
import com.moshy.drugcalc.types.datasource.DBConfig
import com.moshy.drugcalc.types.datasource.DataSourceDelegate
import com.moshy.drugcalc.types.datasource.DrugCalcDataSource
import com.moshy.drugcalc.types.datasource.UserDataSource
import io.ktor.server.application.*
import io.ktor.server.plugins.di.*
import io.ktor.server.plugins.forwardedheaders.XForwardedHeaders
import kotlinx.serialization.json.Json

// main ktor entrypoint
internal suspend fun Application.initializeKtorModule(config: AppConfig.App) {
    configureModule(config)
}

/*
 * Wiring is handled through Ktor DI so that plugins, routes and tests resolve the same
 * singleton instances. Callers can register overrides in [configureDependencies] before
 * the defaults are installed.
 */
internal fun Application.configureModule(
    config: AppConfig.App,
    installApiDocs: Boolean = true,
    configureDependencies: DependencyRegistry.() -> Unit = {},
) {
    install(DI)
    dependencies {
        provide<AppConfig.App> { config }
        provide<AppConfig.DevFlags> { config.flags }
        provide<AppConfig.Http> { config.http }
        provide<AppConfig.Http.Limits> { config.http.limits }
        provide<AppConfig.Jwt> { config.jwt }
        provide<DBConfig> { config.db }
        provide<DataController.Config> { config.datacontroller }
        provide<Evaluator.Config> { config.evaluator }
        provide<Json> { JsonWithLenientIsoDuration }

        configureDependencies()

        provideIfAbsent<PasswordHasher> { Argon2PasswordHasher() }
        provideIfAbsent<DrugCalcDataSource> {
            val appConfig = resolve<AppConfig.App>()
            val source = try {
                getDataSource(resolve<DBConfig>())
            } catch (t: Throwable) {
                val (_, cause) = getDataInitFailure(t) ?: throw t
                throw IllegalArgumentException("DB init failed; verify config file contents", cause)
            }
            try {
                if (source.isDbEmpty() && !appConfig.flags.allowEmptyDb)
                    throw IllegalArgumentException("disallowed empty db state")
            } catch (t: Throwable) {
                source.close()
                throw t
            }
            source
        }
        provideIfAbsent<UserService> {
            UserService(resolve<UserDataSource>(), resolve<PasswordHasher>())
        }
        provideIfAbsent<DataController> {
            DataController(resolve<DataController.Config>(), resolve<DataSourceDelegate>())
        }
        provideIfAbsent<Evaluator> { Evaluator(resolve<Evaluator.Config>()) }
        provideIfAbsent<JwtService> {
            JwtService(resolve<AppConfig.Jwt>(), resolve<UserService>())
        }
    }

    configureExceptions()
    install(XForwardedHeaders)
    configureLimits()
    configureSerialization()
    configureSecurity()
    configureApiRoutes(installApiDocs)
}

/*
 * this is separated from initializeKtorModule in that the service instances are passed;
 * this permits unit testing authentication-related parts
 */
internal fun Application.configureModule(
    config: AppConfig.App,
    userService: UserService,
    dataController: DataController,
    evaluator: Evaluator,
    installApiDocs: Boolean = true,
) {
    configureModule(config, installApiDocs) {
        provide<UserService> { userService }
        provide<DataController> { dataController }
        provide<Evaluator> { evaluator }
    }
}

private inline fun <reified T : Any> DependencyRegistry.provideIfAbsent(
    noinline provide: suspend DependencyResolver.() -> T,
) {
    if (!contains(DependencyKey<T>()))
        provide<T>(provide = provide)
}
