package com.moshy.drugcalc.server.http.routing

import com.moshy.drugcalc.server.http.routing.util.get
import io.ktor.resources.Resource
import io.ktor.server.application.*
import io.ktor.server.plugins.di.dependencies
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
        // Per-client, shared global, and login buckets are installed application-wide in
        // configureLimits; bulk endpoints charge item slots after authentication.
        route("api") {
            if (installApiDocs)
                configureOpenApiDocRoute(monitor)
            configureLoginRoutes()
            configureDataRoutes()
            configureCalcRoutes()
        }
        // Heartbeat is exempt from all rate limiting.
        get<Heartbeat, String> {
            "OK"
        }
    }
}
