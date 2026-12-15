package com.moshy.drugcalc.server.http

import com.moshy.drugcalc.server.http.util.*
import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO_ALL
import com.moshy.drugcalc.types.login.UserRequest
import io.ktor.client.call.*
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
// unstarred import so it takes precedence for assert(DoesNotThrow|Throws)
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.Test

internal class LoginApiEndpointsTest {

    /*
     * /api/login/ POST
     */

    @Test
    fun `rejects a bad password`() = withServer(RO_ALL, users) {
        postJson("/api/login") {
            setBody(UserRequest(TESTING_ADMIN, "wrong"))
        }.apply {
            assertEquals(HttpStatusCode.Unauthorized, status)
        }
    }

    @Test
    fun `rejects an unknown user`() = withServer(RO_ALL, users) {
        postJson("/api/login") {
            setBody(UserRequest("missing", "whatever"))
        }.apply {
            assertEquals(HttpStatusCode.Unauthorized, status)
        }
    }

    @Test
    fun testPostLogin() = withServer(RO_ALL, users) {
        get("/api/-test-a-/role") {
            bearerAuth(loginAdmin(users))
        }.apply {
            assertEquals(HttpStatusCode.OK, status)
            val body = assertDoesNotThrow { body<Map<String, String>>() }
            assertEquals("true", body["admin"])
        }
        get("/api/-test-a-/role") {
            bearerAuth(loginOther(users))
        }.apply {
            assertEquals(HttpStatusCode.OK, status)
            val body = assertDoesNotThrow { body<Map<String, String>>() }
            assertEquals("false", body["admin"])
        }
    }

    companion object {
        private val users = runBlocking { testingUserService() }
    }
}