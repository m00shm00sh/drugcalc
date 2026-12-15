package com.moshy.drugcalc.server.util

import java.security.SecureRandom
import java.util.Base64

/** Generates a random JWT secret. */
internal fun generateRandomSecret(): String =
    ByteArray(32)
        .also(SecureRandom()::nextBytes)
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
