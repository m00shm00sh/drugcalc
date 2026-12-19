package com.moshy.drugcalc.server.http.plugins

import com.moshy.drugcalc.server.http.JwtService
import com.moshy.drugcalc.server.util.AccessException
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.response.respond
import io.ktor.server.routing.Route


internal val AdminRoleAuthorizationPlugin = createRouteScopedPlugin("AdminRole") {
    on(AuthenticationChecked) { call ->
        val isAdmin = JwtService.getIsAdmin(call)
        when (isAdmin) {
            null -> throw IllegalStateException("unexpected null auth token")
            false -> call.respond(HttpStatusCode.Forbidden)
            true -> {}
        }
    }
}

internal fun Route.authenticatedAsAdmin(
    vararg authenticationConfigurations: String? = arrayOf<String?>(null),
    build: Route.() -> Unit
): Route =
    authenticate(
        configurations = authenticationConfigurations,
        AuthenticationStrategy.FirstSuccessful,
        build = {
            install(AdminRoleAuthorizationPlugin)
            build()
        }
    )


/** Require an authenticated admin principal when [condition] is true on an optionally authenticated route. */
internal fun ApplicationCall.requireAdminWhen(condition: Boolean) {
    if (!condition)
        return
    when (JwtService.getIsAdmin(this)) {
        true -> {}
        false -> throw AccessException("admin role required")
        null -> {
            if (JwtService.getUser(this) == null)
                throw AuthenticationFailure("authentication required")
            throw AccessException("admin role required")
        }
    }
}
