package com.moshy.drugcalc.server.http

import com.moshy.drugcalc.dbtest.getTestingDataSource
import com.moshy.drugcalc.server.http.util.Sha256PasswordHasher
import com.moshy.drugcalc.types.login.StoredUser
import com.moshy.drugcalc.types.login.User
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class UserDataSourceTest {
    @Test
    fun `putUser stores identity and credentials`() = runBlocking {
        val source = getTestingDataSource()
        val hash = Sha256PasswordHasher().hash("secret")
        val stored = StoredUser("alice", hash, isAdmin = true)

        assertTrue(source.putUser(stored))
        assertEquals(User("alice", true), source.getUser("alice"))
        assertEquals(stored, source.getUserCredentials("alice"))
    }

    @Test
    fun `putUser updates an existing user`() = runBlocking {
        val source = getTestingDataSource()
        val hasher = Sha256PasswordHasher()
        source.putUser(StoredUser("alice", hasher.hash("old"), isAdmin = false))

        val updated = StoredUser("alice", hasher.hash("new"), isAdmin = true)
        assertTrue(source.putUser(updated))
        assertEquals(updated, source.getUserCredentials("alice"))
        assertFalse(hasher.verify("old", source.getUserCredentials("alice")!!.passwordHash))
        assertTrue(hasher.verify("new", source.getUserCredentials("alice")!!.passwordHash))
    }

    @Test
    fun `missing users return null`() = runBlocking {
        val source = getTestingDataSource()

        assertNull(source.getUser("missing"))
        assertNull(source.getUserCredentials("missing"))
    }
}
