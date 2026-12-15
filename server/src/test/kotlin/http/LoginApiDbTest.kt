package com.moshy.drugcalc.server.http

import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO_ALL
import com.moshy.drugcalc.dbtest.getTestingDataSource
import com.moshy.drugcalc.server.http.user.UserService
import com.moshy.drugcalc.server.http.util.Sha256PasswordHasher
import com.moshy.drugcalc.server.http.util.postJson
import com.moshy.drugcalc.server.http.util.withServer
import com.moshy.drugcalc.types.login.LoginResponse
import com.moshy.drugcalc.types.login.StoredUser
import com.moshy.drugcalc.types.login.UserRequest
import io.ktor.client.call.body
import io.ktor.client.request.setBody
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

internal class LoginApiDbTest {
    @Test
    fun `login authenticates a database user`() = runBlocking {
        val service = databaseUserService()
        withServer(RO_ALL, service) {
            postJson("/api/login") {
                setBody(UserRequest(USER, PASSWORD))
            }.apply {
                assertEquals(HttpStatusCode.OK, status)
                assertFalse(body<LoginResponse>().token.isEmpty())
            }
        }
    }

    @Test
    fun `login rejects a wrong password for a database user`() = runBlocking {
        val service = databaseUserService()
        withServer(RO_ALL, service) {
            postJson("/api/login") {
                setBody(UserRequest(USER, "wrong"))
            }.apply {
                assertEquals(HttpStatusCode.Unauthorized, status)
            }
        }
    }

    private suspend fun databaseUserService(): UserService {
        val source = getTestingDataSource()
        val hasher = Sha256PasswordHasher()
        source.putUser(StoredUser(USER, hasher.hash(PASSWORD), isAdmin = false))
        return UserService(source, hasher)
    }

    private companion object {
        const val USER = "db-user"
        const val PASSWORD = "db-password"
    }
}
