package com.moshy.drugcalc.server.http.user

import kotlinx.coroutines.runBlocking
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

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
    fun `hash length cap rejects oversized hashes and accepts the maximum`() = runBlocking {
        val salt = ByteArray(16) { 1 }
        fun encode(hash: ByteArray): String {
            fun b64(bytes: ByteArray) = Base64.getEncoder().withoutPadding().encodeToString(bytes)
            return "\$argon2id\$v=19\$m=1024,t=1,p=1\$${b64(salt)}\$${b64(hash)}"
        }

        assertFalse(hasher.verify(PASSWORD, encode(ByteArray(65))))

        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(1024)
            .withIterations(1)
            .withParallelism(1)
            .build()
        val hash = ByteArray(64)
        Argon2BytesGenerator().apply { init(params) }
            .generateBytes(PASSWORD.toByteArray(Charsets.UTF_8), hash)
        assertTrue(hasher.verify(PASSWORD, encode(hash)))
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
