package com.moshy.drugcalc.types.login

/** Identity of a user, without any credential material. */
data class User(
    val name: String,
    val isAdmin: Boolean = false,
)

/** A stored user record, including the encoded password hash. */
data class StoredUser(
    val name: String,
    val passwordHash: String,
    val isAdmin: Boolean = false,
) {
    override fun toString() =
        "StoredUser(${name}, *****, admin=${isAdmin})"
}
