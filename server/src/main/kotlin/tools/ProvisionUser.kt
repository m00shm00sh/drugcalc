package com.moshy.drugcalc.server.tools

import com.moshy.drugcalc.db.getDataInitFailure
import com.moshy.drugcalc.db.getDataSource
import com.moshy.drugcalc.server.http.user.Argon2PasswordHasher
import com.moshy.drugcalc.server.http.user.PasswordHasher
import com.moshy.drugcalc.server.util.AppConfig
import com.moshy.drugcalc.types.datasource.UserDataSource
import com.moshy.drugcalc.types.login.StoredUser
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess

private const val USAGE = "usage: provisionUser [-a|--admin] [-g|--generate] <username>"

internal data class ProvisionOptions(
    val username: String,
    val admin: Boolean,
    val generatePassword: Boolean,
)

internal fun parseProvisionOptions(args: Array<String>): ProvisionOptions {
    var admin = false
    var generatePassword = false
    val positional = mutableListOf<String>()
    for (arg in args) {
        when (arg) {
            "-a", "--admin" -> admin = true
            "-g", "--generate" -> generatePassword = true
            else -> {
                require(!arg.startsWith("-")) { "unknown option: $arg" }
                positional += arg
            }
        }
    }
    require(positional.size == 1) { USAGE }
    return ProvisionOptions(positional.single(), admin, generatePassword)
}

/** Resolve a password from either the generator or one non-blank line from stdin. */
internal fun resolvePassword(
    generate: Boolean,
    readLine: () -> String?,
    generatePassword: () -> String,
): String {
    if (generate)
        return generatePassword()
    return readLine()
        ?.takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException("password must be provided on stdin")
}

/** Insert or update [username], preserving an existing admin flag unless [admin] promotes it. */
internal suspend fun provisionUser(
    username: String,
    password: String,
    admin: Boolean,
    source: UserDataSource,
    hasher: PasswordHasher,
): StoredUser {
    val existing = source.getUserCredentials(username)
    val stored = StoredUser(
        name = username,
        passwordHash = hasher.hash(password),
        isAdmin = admin || existing?.isAdmin == true,
    )
    source.putUser(stored)
    return stored
}

fun main(args: Array<String>) {
    val options = try {
        parseProvisionOptions(args)
    } catch (e: IllegalArgumentException) {
        System.err.println(e.message)
        exitProcess(2)
    }

    val stdin = System.`in`.bufferedReader()
    val password = try {
        resolvePassword(options.generatePassword, stdin::readLine) { generateRandomString(64) }
    } catch (e: IllegalArgumentException) {
        System.err.println(e.message)
        exitProcess(2)
    }

    val config = AppConfig.config(emptyArray())
    val source = try {
        getDataSource(config.db)
    } catch (t: Throwable) {
        val (_, cause) = getDataInitFailure(t) ?: throw t
        throw IllegalArgumentException("DB init failed; verify config file contents", cause)
    }

    runBlocking {
        try {
            val stored = provisionUser(
                username = options.username,
                password = password,
                admin = options.admin,
                source = source,
                hasher = Argon2PasswordHasher(),
            )
            println("user: ${stored.name}")
            if (options.generatePassword)
                println("password: $password")
            println("admin: ${stored.isAdmin}")
        } finally {
            source.close()
        }
    }
}
