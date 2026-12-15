package com.moshy.drugcalc.server.http.user

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class Argon2PasswordHasherTest {
    private val hasher = cheapHasher()

    @Test
    fun `hash and verify round trip`() = runBlocking {
        val encoded = hasher.hash(PASSWORD)
        assertTrue(encoded.startsWith("\$argon2id\$v=19\$m=1024,t=1,p=1\$"))
        assertTrue(hasher.verify(PASSWORD, encoded))
    }

    @Test
    fun `wrong password is rejected`() = runBlocking {
        val encoded = hasher.hash(PASSWORD)
        assertFalse(hasher.verify("wrong", encoded))
    }

    @Test
    fun `same password gets unique salts`() = runBlocking {
        assertNotEquals(hasher.hash(PASSWORD), hasher.hash(PASSWORD))
    }

    @Test
    fun `verification uses parameters embedded in the hash`() = runBlocking {
        val encoded = hasher.hash(PASSWORD)
        assertTrue(Argon2PasswordHasher().verify(PASSWORD, encoded))
    }

    @Test
    fun `malformed hashes are rejected`() = runBlocking {
        for (encoded in listOf(
            "",
            "not-a-hash",
            "\$argon2i\$v=19\$m=1024,t=1,p=1\$c2FsdA\$aGFzaA",
            "\$argon2id\$v=16\$m=1024,t=1,p=1\$c2FsdA\$aGFzaA",
            "\$argon2id\$v=19\$m=1024,t=1\$c2FsdA\$aGFzaA",
            "\$argon2id\$v=19\$m=0,t=1,p=1\$c2FsdA\$aGFzaA",
            "\$argon2id\$v=19\$m=1024,t=0,p=1\$c2FsdA\$aGFzaA",
            "\$argon2id\$v=19\$m=1024,t=1,p=0\$c2FsdA\$aGFzaA",
            "\$argon2id\$v=19\$m=1024,t=1,p=1\$not-base64\$aGFzaA",
            "\$argon2id\$v=19\$m=1024,t=1,p=1\$c2FsdA\$not-base64",
        )) {
            assertFalse(hasher.verify(PASSWORD, encoded), encoded)
        }
    }

    @Test
    fun `unknown-user verification fails without throwing`() = runBlocking {
        assertFalse(hasher.verifyUnknownUser(PASSWORD))
    }

    @Test
    fun `production defaults are argon2id with expected parameters`() = runBlocking {
        val encoded = Argon2PasswordHasher().hash(PASSWORD)
        assertTrue(encoded.startsWith("\$argon2id\$v=19\$m=19456,t=2,p=1\$"))
    }

    private fun cheapHasher() = Argon2PasswordHasher(
        memoryKb = 1024,
        iterations = 1,
        parallelism = 1,
        maxConcurrentHashes = 1,
    )

    private companion object {
        const val PASSWORD = "correct horse battery staple"
    }
}
