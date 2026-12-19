package com.moshy.drugcalc.server.http

import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO_ALL
import com.moshy.drugcalc.server.http.util.TESTING_ADMIN
import com.moshy.drugcalc.server.http.util.TESTING_ADMIN_PASS
import com.moshy.drugcalc.server.http.util.postJson
import com.moshy.drugcalc.server.http.util.testingUserService
import com.moshy.drugcalc.server.http.util.withServer
import com.moshy.drugcalc.server.util.AppConfig
import com.moshy.drugcalc.types.login.UserRequest
import io.ktor.client.HttpClient
import io.ktor.client.request.setBody
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

internal class LoginApiThrottleTest {
    @Test
    fun `successful login resets failure count`() = runBlocking {
        withServer(
            RO_ALL,
            testingUserService(),
            loginThrottle = AppConfig.LoginThrottle(
                maxFailures = 3,
                failureWindow = 1.minutes,
                lockout = 1.minutes,
            ),
        ) {
            repeat(2) {
                login(TESTING_ADMIN, "wrong").let { assertEquals(HttpStatusCode.Unauthorized, it) }
            }
            assertEquals(HttpStatusCode.OK, login(TESTING_ADMIN, TESTING_ADMIN_PASS))
            repeat(2) {
                login(TESTING_ADMIN, "wrong").let { assertEquals(HttpStatusCode.Unauthorized, it) }
            }
            assertEquals(HttpStatusCode.OK, login(TESTING_ADMIN, TESTING_ADMIN_PASS))
        }
    }

    @Test
    fun `locked username is rejected even with the correct password`() = runBlocking {
        withServer(
            RO_ALL,
            testingUserService(),
            loginThrottle = AppConfig.LoginThrottle(
                maxFailures = 2,
                failureWindow = 1.minutes,
                lockout = 1.minutes,
            ),
        ) {
            repeat(2) {
                login(TESTING_ADMIN, "wrong").let { assertEquals(HttpStatusCode.Unauthorized, it) }
            }
            assertEquals(HttpStatusCode.Unauthorized, login(TESTING_ADMIN, TESTING_ADMIN_PASS))
        }
    }

    private suspend fun HttpClient.login(name: String, pass: String): HttpStatusCode =
        postJson("/api/login") {
            setBody(UserRequest(name, pass))
        }.status
}
