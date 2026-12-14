package com.moshy.drugcalc.server.http.util

import com.moshy.drugcalc.server.http.user.UserService
import com.moshy.drugcalc.types.login.StoredUser

internal suspend fun testingUserService(): UserService {
    val source = InMemoryUserDataSource()
    val hasher = Sha256PasswordHasher()
    source.putUser(
        StoredUser(
            name = TESTING_ADMIN,
            passwordHash = hasher.hash(TESTING_ADMIN_PASS),
            isAdmin = true,
        )
    )
    source.putUser(
        StoredUser(
            name = TESTING_OTHER,
            passwordHash = hasher.hash(TESTING_OTHER_PASS),
            isAdmin = false,
        )
    )
    return UserService(source, hasher)
}

internal const val TESTING_ADMIN = "test-admin"
internal const val TESTING_OTHER = "test-other"
internal const val TESTING_ADMIN_PASS = "test-admin-pass"
internal const val TESTING_OTHER_PASS = "test-other-pass"
