package com.moshy.drugcalc.server.tools

import com.moshy.drugcalc.server.http.util.InMemoryUserDataSource
import com.moshy.drugcalc.server.http.util.Sha256PasswordHasher
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class ProvisionUserTest {
    @Test
    fun `parses username and admin flag`() {
        for (flag in listOf("-a", "--admin")) {
            val options = parseProvisionOptions(arrayOf(flag, "alice"))
            assertEquals("alice", options.username)
            assertTrue(options.admin)
            assertFalse(options.generatePassword)
        }
    }

    @Test
    fun `parses generate password flag`() {
        for (flag in listOf("-g", "--generate")) {
            val options = parseProvisionOptions(arrayOf(flag, "alice"))
            assertEquals("alice", options.username)
            assertTrue(options.generatePassword)
        }
    }

    @Test
    fun `parses non-admin user`() {
        val options = parseProvisionOptions(arrayOf("alice"))
        assertEquals("alice", options.username)
        assertFalse(options.admin)
        assertFalse(options.generatePassword)
    }

    @Test
    fun `rejects missing or extra usernames`() {
        assertThrows<IllegalArgumentException> { parseProvisionOptions(emptyArray()) }
        assertThrows<IllegalArgumentException> { parseProvisionOptions(arrayOf("a", "b")) }
    }

    @Test
    fun `rejects unknown options`() {
        assertThrows<IllegalArgumentException> { parseProvisionOptions(arrayOf("--root", "alice")) }
    }

    @Test
    fun `generates a password only when requested`() {
        assertEquals(
            "generated",
            resolvePassword(generate = true, readLine = { error("must not read stdin") }) { "generated" },
        )
        assertEquals(
            "from-stdin",
            resolvePassword(generate = false, readLine = { "from-stdin" }) { error("must not generate") },
        )
    }

    @Test
    fun `rejects empty or blank stdin passwords`() {
        for (value in listOf(null, "", "   ")) {
            assertThrows<IllegalArgumentException> {
                resolvePassword(generate = false, readLine = { value }) { error("must not generate") }
            }
        }
    }

    @Test
    fun `inserts a non-admin user with a hashed password`() = runBlocking {
        val source = InMemoryUserDataSource()
        val hasher = Sha256PasswordHasher()
        val stored = provisionUser("alice", "secret", false, source, hasher)

        assertFalse(stored.isAdmin)
        assertEquals(stored, source.getUserCredentials("alice"))
        assertTrue(hasher.verify("secret", stored.passwordHash))
        assertFalse(hasher.verify("wrong", stored.passwordHash))
    }

    @Test
    fun `promotes an existing user with the admin flag`() = runBlocking {
        val source = InMemoryUserDataSource()
        val hasher = Sha256PasswordHasher()
        val oldHash = provisionUser("alice", "secret", false, source, hasher).passwordHash

        val stored = provisionUser("alice", "new-secret", true, source, hasher)
        assertTrue(stored.isAdmin)
        assertTrue(hasher.verify("new-secret", stored.passwordHash))
        assertNotEquals(oldHash, stored.passwordHash)
    }

    @Test
    fun `preserves an existing admin flag when the flag is absent`() = runBlocking {
        val source = InMemoryUserDataSource()
        val hasher = Sha256PasswordHasher()
        provisionUser("alice", "secret", true, source, hasher)

        val stored = provisionUser("alice", "new-secret", false, source, hasher)
        assertTrue(stored.isAdmin)
        assertTrue(hasher.verify("new-secret", stored.passwordHash))
    }
}
