package com.moshy.drugcalc.server.http.util

import com.moshy.drugcalc.types.datasource.UserDataSource
import com.moshy.drugcalc.types.login.StoredUser
import com.moshy.drugcalc.types.login.User
import java.util.concurrent.ConcurrentHashMap

/** In-memory test user storage. Production uses the database-backed data source. */
internal class InMemoryUserDataSource : UserDataSource {
    private val users = ConcurrentHashMap<String, StoredUser>()

    override suspend fun getUser(name: String): User? =
        users[name]?.let { User(it.name, it.isAdmin) }

    override suspend fun getUserCredentials(name: String): StoredUser? =
        users[name]

    override suspend fun putUser(user: StoredUser): Boolean {
        users[user.name] = user
        return true
    }
}
