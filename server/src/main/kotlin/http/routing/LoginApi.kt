package com.moshy.drugcalc.server.http.routing

import com.moshy.drugcalc.common.metrics.incrementCounter
import com.moshy.drugcalc.server.http.*
import com.moshy.drugcalc.server.http.plugins.AuthenticationFailure
import com.moshy.drugcalc.server.http.plugins.LOGIN_RATE_LIMIT
import com.moshy.drugcalc.server.http.routing.util.*
import com.moshy.drugcalc.server.http.user.*
import com.moshy.drugcalc.server.util.AppConfig
import com.moshy.drugcalc.types.login.LoginResponse
import com.moshy.drugcalc.types.login.UserRequest
import io.ktor.resources.Resource
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.routing.*
import io.micrometer.core.instrument.MeterRegistry


@Resource("login")
internal class LoginRoute

@Resource("-test-a-")
internal class AuthTestRoute {
    @Resource("role")
    internal class Role(val parent: AuthTestRoute)
}

internal fun Route.configureLoginRoutes() {
    val flags: AppConfig.DevFlags by dependencies
    val jwt: JwtService by dependencies
    val userService: UserService by dependencies
    val meterRegistry: MeterRegistry? by dependencies
    val loginLimiter: LoginAttemptLimiter by dependencies
    rateLimit(LOGIN_RATE_LIMIT) {
        post<LoginRoute, UserRequest, LoginResponse> { _, req ->
            if (loginLimiter.retryAfterMillis(req.name) != null) {
                meterRegistry.incrementCounter("drugcalc.auth.login", "outcome", "throttled")
                throw AuthenticationFailure("bad login")
            }
            val user = try {
                userService.authenticate(req.name, req.pass)
            } catch (t: Throwable) {
                meterRegistry.incrementCounter("drugcalc.auth.login", "outcome", "error")
                throw t
            }
            if (user == null) {
                loginLimiter.recordFailure(req.name)
                meterRegistry.incrementCounter("drugcalc.auth.login", "outcome", "failure")
                throw AuthenticationFailure("bad login")
            }
            loginLimiter.recordSuccess(req.name)
            meterRegistry.incrementCounter("drugcalc.auth.login", "outcome", "success")
            val token = jwt.createToken(user)
            LoginResponse(token)
        }
    }
    if (flags.enableTestonlyEndpoints) {
        authenticate {
            get<AuthTestRoute.Role, Map<String, String>> { _ ->
                val user = userService.findUser(JwtService.getUser(call))!!
                mapOf(
                    "user" to user.name,
                    "admin" to user.isAdmin.toString()
                )
            }
        }
    }
}
