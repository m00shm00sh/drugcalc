package com.moshy.drugcalc.server.http.user

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Argon2id password hasher.
 *
 * Hashes are encoded as standard PHC strings, so the parameters and salt used for each password
 * are carried with the hash and verification does not depend on the current defaults.
 */
internal class Argon2PasswordHasher(
    private val memoryKb: Int = DEFAULT_MEMORY_KB,
    private val iterations: Int = DEFAULT_ITERATIONS,
    private val parallelism: Int = DEFAULT_PARALLELISM,
    maxConcurrentHashes: Int = DEFAULT_MAX_CONCURRENT_HASHES,
) : PasswordHasher {
    private val params = Params(memoryKb, iterations, parallelism)
    private val hashDispatcher = Dispatchers.Default.limitedParallelism(maxConcurrentHashes)
    private val dummyHash: String by lazy { hashBlocking(randomPassword()) }

    init {
        require(memoryKb >= 8 * parallelism) {
            "Argon2 memory must be at least 8 KiB per lane"
        }
        require(iterations >= 1) { "Argon2 iterations must be positive" }
        require(parallelism >= 1) { "Argon2 parallelism must be positive" }
        require(maxConcurrentHashes >= 1) { "maxConcurrentHashes must be positive" }
    }

    override suspend fun hash(password: String): String =
        withContext(hashDispatcher) { hashBlocking(password) }

    override suspend fun verify(password: String, encodedHash: String): Boolean =
        withContext(hashDispatcher) { verifyBlocking(password, encodedHash) }

    override suspend fun verifyUnknownUser(password: String): Boolean =
        withContext(hashDispatcher) { verifyBlocking(password, dummyHash) }

    private fun hashBlocking(password: String): String =
        randomSalt().let { salt ->
            val hash = derive(password, salt, params, HASH_BYTES)
            encode(params, salt, hash)
        }

    private fun verifyBlocking(password: String, encodedHash: String): Boolean {
        val parsed = parse(encodedHash) ?: return false
        val actual = derive(password, parsed.salt, parsed.params, parsed.hash.size)
        return MessageDigest.isEqual(actual, parsed.hash)
    }

    private fun derive(password: String, salt: ByteArray, params: Params, hashBytes: Int): ByteArray {
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(params.memoryKb)
            .withIterations(params.iterations)
            .withParallelism(params.parallelism)
            .build()
        val generator = Argon2BytesGenerator().apply { init(parameters) }
        return ByteArray(hashBytes).also { output ->
            generator.generateBytes(password.toByteArray(Charsets.UTF_8), output)
        }
    }

    private fun encode(params: Params, salt: ByteArray, hash: ByteArray): String =
        buildString {
            append('$')
            append("argon2id")
            append('$')
            append("v=")
            append(SERIALIZED_VERSION)
            append('$')
            append("m=")
            append(params.memoryKb)
            append(",t=")
            append(params.iterations)
            append(",p=")
            append(params.parallelism)
            append('$')
            append(base64(salt))
            append('$')
            append(base64(hash))
        }

    private fun parse(encodedHash: String): ParsedHash? {
        val parts = encodedHash.split('$')
        if (parts.size != 6 || parts[0].isNotEmpty())
            return null
        if (parts[1] != "argon2id" || parts[2] != "v=$SERIALIZED_VERSION")
            return null

        val parameterParts = parts[3].split(',')
        if (parameterParts.size != 3)
            return null
        fun parameter(name: String): Int? =
            parameterParts.firstOrNull { it.startsWith("$name=") }
                ?.substringAfter('=')
                ?.toIntOrNull()

        val params = Params(
            memoryKb = parameter("m") ?: return null,
            iterations = parameter("t") ?: return null,
            parallelism = parameter("p") ?: return null,
        )
        val salt = decode(parts[4]) ?: return null
        val hash = decode(parts[5]) ?: return null

        if (params.memoryKb < 8 * params.parallelism)
            return null
        if (params.iterations < 1 || params.parallelism < 1)
            return null
        if (params.memoryKb > MAX_PARSED_MEMORY_KB || params.iterations > MAX_PARSED_ITERATIONS)
            return null
        if (params.parallelism > MAX_PARSED_PARALLELISM)
            return null
        if (salt.size !in MIN_SALT_BYTES..MAX_SALT_BYTES)
            return null
        if (hash.size !in 1..MAX_HASH_BYTES)
            return null

        return ParsedHash(params, salt, hash)
    }

    private fun randomSalt(): ByteArray =
        ByteArray(SALT_BYTES).also(SECURE_RANDOM::nextBytes)

    private fun randomPassword(): String =
        ByteArray(32).also(SECURE_RANDOM::nextBytes).let(::base64)

    private fun base64(bytes: ByteArray): String =
        Base64.getEncoder().withoutPadding().encodeToString(bytes)

    private fun decode(value: String): ByteArray? =
        runCatching { Base64.getDecoder().decode(value) }.getOrNull()

    private data class Params(
        val memoryKb: Int,
        val iterations: Int,
        val parallelism: Int,
    )

    private data class ParsedHash(
        val params: Params,
        val salt: ByteArray,
        val hash: ByteArray,
    )

    private companion object {
        const val DEFAULT_MEMORY_KB = 19_456
        const val DEFAULT_ITERATIONS = 2
        const val DEFAULT_PARALLELISM = 1
        const val DEFAULT_MAX_CONCURRENT_HASHES = 2

        const val SALT_BYTES = 16
        const val HASH_BYTES = 32
        const val MIN_SALT_BYTES = 8
        const val MAX_SALT_BYTES = 64
        const val MAX_HASH_BYTES = 64
        const val SERIALIZED_VERSION = 19

        const val MAX_PARSED_MEMORY_KB = 1 shl 20
        const val MAX_PARSED_ITERATIONS = 100
        const val MAX_PARSED_PARALLELISM = 64

        val SECURE_RANDOM = SecureRandom()
    }
}
