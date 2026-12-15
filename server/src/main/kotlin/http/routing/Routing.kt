package com.moshy.drugcalc.server.http.routing

import com.moshy.drugcalc.server.http.plugins.GLOBAL_RATE_LIMIT
import com.moshy.drugcalc.server.http.routing.util.get
import io.ktor.resources.Resource
import io.ktor.server.application.*
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.resources.Resources
import io.ktor.server.routing.*
import kotlinx.serialization.json.Json

@Resource("api")
internal class Heartbeat()

/** Path of the [Heartbeat] route, used to exempt it from rate limiting. */
internal const val HEARTBEAT_PATH = "/api"

internal fun Application.configureApiRoutes(installApiDocs: Boolean = true) {
    val jsonModule: Json by dependencies
    install(Resources) {
        serializersModule = jsonModule.serializersModule
    }
    install(IgnoreTrailingSlash)
    routing {
        // Per-client limiting is installed application-wide in configureLimits;
        // this adds the shared global bucket on top of it.
        rateLimit(GLOBAL_RATE_LIMIT) {
            route("api") {
                if (installApiDocs)
                    configureOpenApiDocRoute(monitor)
                configureLoginRoutes()
                configureDataRoutes()
                configureCalcRoutes()
            }
        }
        // Heartbeat is exempt from all rate limiting.
        get<Heartbeat, String> {
            "OK"
        }
    }
}
