package com.moshy.drugcalc.server.http.user

import com.moshy.drugcalc.types.datasource.UserDataSource
import com.moshy.drugcalc.types.login.User

internal class UserService(
    private val source: UserDataSource,
    private val hasher: PasswordHasher,
) {
    suspend fun findUser(name: String?): User? =
        name?.let { source.getUser(it) }

    suspend fun authenticate(name: String, pass: String): User? {
        val stored = source.getUserCredentials(name)
        if (stored == null) {
            hasher.verifyUnknownUser(pass)
            return null
        }
        return if (hasher.verify(pass, stored.passwordHash))
            User(stored.name, stored.isAdmin)
        else
            null
    }
}
