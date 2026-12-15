package com.moshy.drugcalc.server.http.user

import com.moshy.drugcalc.server.http.util.InMemoryUserDataSource
import com.moshy.drugcalc.server.http.util.Sha256PasswordHasher
import com.moshy.drugcalc.types.login.StoredUser
import com.moshy.drugcalc.types.login.User
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

internal class UserServiceTest {
    @Test
    fun `findUser returns identity only`() = runBlocking {
        val hasher = Sha256PasswordHasher()
        val source = sourceWithUser(hasher, ADMIN)
        val service = UserService(source, hasher)

        assertEquals(User(ADMIN.name, ADMIN.isAdmin), service.findUser(ADMIN.name))
        assertNull(service.findUser("missing"))
    }

    @Test
    fun `authenticate accepts the correct password`() = runBlocking {
        val hasher = Sha256PasswordHasher()
        val service = UserService(sourceWithUser(hasher, ADMIN), hasher)

        assertEquals(User(ADMIN.name, ADMIN.isAdmin), service.authenticate(ADMIN.name, PASSWORD))
    }

    @Test
    fun `authenticate rejects a wrong password`() = runBlocking {
        val hasher = Sha256PasswordHasher()
        val service = UserService(sourceWithUser(hasher, ADMIN), hasher)

        assertNull(service.authenticate(ADMIN.name, "wrong"))
    }

    @Test
    fun `authenticate performs a dummy verification for unknown users`() = runBlocking {
        val recording = RecordingHasher(Sha256PasswordHasher())
        val service = UserService(InMemoryUserDataSource(), recording)

        assertNull(service.authenticate("missing", PASSWORD))
        assertEquals(1, recording.unknownCalls)
        assertEquals(0, recording.verifyCalls)
    }

    private suspend fun sourceWithUser(hasher: PasswordHasher, user: StoredUser): InMemoryUserDataSource =
        InMemoryUserDataSource().apply {
            putUser(user.copy(passwordHash = hasher.hash(PASSWORD)))
        }

    private class RecordingHasher(
        private val delegate: PasswordHasher,
    ) : PasswordHasher {
        var verifyCalls = 0
        var unknownCalls = 0

        override suspend fun hash(password: String): String =
            delegate.hash(password)

        override suspend fun verify(password: String, encodedHash: String): Boolean {
            verifyCalls++
            return delegate.verify(password, encodedHash)
        }

        override suspend fun verifyUnknownUser(password: String): Boolean {
            unknownCalls++
            return delegate.verifyUnknownUser(password)
        }
    }

    private companion object {
        const val PASSWORD = "secret"
        val ADMIN = StoredUser("admin", "unused", true)
    }
}
