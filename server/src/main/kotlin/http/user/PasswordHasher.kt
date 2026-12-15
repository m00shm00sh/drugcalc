package com.moshy.drugcalc.server.http.user

/** Password hashing abstraction used by [UserService].
 *
 * The concrete algorithm is an implementation detail; tests may substitute a cheap hasher.
 */
internal interface PasswordHasher {
    /** Hash a plaintext password for storage. Intended for provisioning and tests. */
    suspend fun hash(password: String): String

    /** Verify [password] against [encodedHash]; malformed or unsupported hashes return false. */
    suspend fun verify(password: String, encodedHash: String): Boolean

    /** Perform a verification-equivalent operation when no stored hash exists.
     *
     * This keeps unknown-user logins from taking a visibly shorter path. The result is ignored.
     */
    suspend fun verifyUnknownUser(password: String): Boolean
}
