package com.moshy.drugcalc.server.http

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.interfaces.JWTVerifier
import com.moshy.drugcalc.server.http.user.*
import com.moshy.drugcalc.server.util.AppConfig
import com.moshy.drugcalc.types.login.User
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.jwt.*
import io.ktor.server.auth.principal
import io.ktor.util.AttributeKey
import kotlin.time.*


internal class JwtService(
    private val jwtConfig: AppConfig.Jwt,
    private val userService: UserService,
) {
    val realm = jwtConfig.realm

    val verifier: JWTVerifier = JWT
        .require(Algorithm.HMAC256(jwtConfig.secret.value))
        .withAudience(jwtConfig.audience)
        .withIssuer(jwtConfig.issuer)
        .build()

    fun createToken(user: User): String {
        @OptIn(ExperimentalTime::class)
        return JWT.create()
            .withAudience(jwtConfig.audience)
            .withIssuer(jwtConfig.issuer)
            .withClaim(CLAIM_USER, user.name)
            .withClaim(CLAIM_ROLE, user.isAdmin)
            .withExpiresAt((Clock.System.now() + jwtConfig.timeout).toJavaInstant())
            .sign(Algorithm.HMAC256(jwtConfig.secret.value))
    }

    suspend fun ApplicationCall.validator(credential: JWTCredential): JWTPrincipal? {
        val username = credential.payload.getClaim(CLAIM_USER).asString() ?: return null
        if (!credential.payload.audience.contains(jwtConfig.audience))
            return null
        // if we have a JWT referencing a non-existent user, then that's clearly a problem
        val user = userService.findUser(username) ?: return null
        attributes.put(VALIDATED_USER_KEY, user)
        return JWTPrincipal(credential.payload)
    }

    companion object {
        private const val CLAIM_USER = "user"
        private const val CLAIM_ROLE = "role"
        private val VALIDATED_USER_KEY = AttributeKey<User>("JwtService.validatedUser")

        fun getValidatedUser(call: ApplicationCall): User? =
            call.attributes.getOrNull(VALIDATED_USER_KEY)

        fun getUser(call: ApplicationCall): String? =
            getValidatedUser(call)?.name
                ?: call.principal<JWTPrincipal>()?.payload?.getClaim(CLAIM_USER)?.asString()

        fun getIsAdmin(call: ApplicationCall): Boolean? =
            getValidatedUser(call)?.isAdmin
                ?: call.principal<JWTPrincipal>()?.payload?.getClaim(CLAIM_ROLE)?.asBoolean()

    }

}
