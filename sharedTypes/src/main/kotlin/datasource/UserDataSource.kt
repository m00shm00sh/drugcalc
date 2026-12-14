package com.moshy.drugcalc.types.datasource

import com.moshy.drugcalc.types.login.StoredUser
import com.moshy.drugcalc.types.login.User

/** User storage used by authentication. */
interface UserDataSource {
    /** Get the identity for [name], or null when no such user exists. */
    suspend fun getUser(name: String): User?

    /** Get the stored credentials for [name], including the password hash. */
    suspend fun getUserCredentials(name: String): StoredUser?

    /** Insert or update a provisioned user. Not exposed by any HTTP route. */
    suspend fun putUser(user: StoredUser): Boolean
}

/** Full application data source: data entries plus user authentication storage. */
interface DrugCalcDataSource : DataSourceDelegate, UserDataSource
