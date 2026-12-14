package com.moshy.drugcalc.server.http.util

import com.moshy.drugcalc.server.http.user.PasswordHasher
import java.security.MessageDigest
import java.util.Base64

/** Test-only cheap hasher. Never use this for production password storage. */
internal class Sha256PasswordHasher : PasswordHasher {
    override suspend fun hash(password: String): String =
        PREFIX + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(password.toByteArray()))

    override suspend fun verify(password: String, encodedHash: String): Boolean =
        MessageDigest.isEqual(
            hash(password).toByteArray(),
            encodedHash.toByteArray(),
        )

    override suspend fun verifyUnknownUser(password: String): Boolean {
        hash(password)
        return false
    }

    private companion object {
        const val PREFIX = "test-sha256:"
    }
}
