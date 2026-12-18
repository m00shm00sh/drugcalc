package com.moshy.drugcalc.server.http

import com.moshy.drugcalc.server.http.util.*
import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO_ALL
import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO_NONE
import com.moshy.drugcalc.server.http.user.UserService
import com.moshy.drugcalc.types.datasource.UserDataSource
import com.moshy.drugcalc.types.login.StoredUser
import com.moshy.drugcalc.types.login.User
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

    @Test
    fun `reuses validated user lookup and reflects admin status changes`() = runBlocking {
        val source = CountingUserDataSource()
        val hasher = Sha256PasswordHasher()
        val hash = hasher.hash(TESTING_ADMIN_PASS)
        source.putUser(StoredUser(TESTING_ADMIN, hash, isAdmin = true))
        val service = UserService(source, hasher)

        withServer(RO_NONE, service) {
            val token = loginAdmin(service)
            source.getUserCalls = 0

            get("/api/-test-a-/role") {
                bearerAuth(token)
            }.apply {
                assertEquals(HttpStatusCode.OK, status)
                val body = body<Map<String, String>>()
                assertEquals("true", body["admin"])
            }
            assertEquals(1, source.getUserCalls)

            source.putUser(StoredUser(TESTING_ADMIN, hash, isAdmin = false))

            get("/api/-test-a-/role") {
                bearerAuth(token)
            }.apply {
                assertEquals(HttpStatusCode.OK, status)
                val body = body<Map<String, String>>()
                assertEquals("false", body["admin"])
            }
            assertEquals(2, source.getUserCalls)

            delete("/api/data") {
                bearerAuth(token)
            }.apply {
                assertEquals(HttpStatusCode.Forbidden, status)
            }
        }
    }

    private class CountingUserDataSource(
        private val delegate: InMemoryUserDataSource = InMemoryUserDataSource(),
    ) : UserDataSource by delegate {
        var getUserCalls = 0

        override suspend fun getUser(name: String): User? {
            getUserCalls++
            return delegate.getUser(name)
        }
    }

    companion object {
        private val users = runBlocking { testingUserService() }
    }
}