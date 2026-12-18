package com.moshy.drugcalc.server.http.plugins

import com.moshy.drugcalc.common.logger
import com.moshy.drugcalc.server.util.AccessException
import com.moshy.drugcalc.server.util.AppConfig
import io.ktor.http.*
import io.ktor.serialization.JsonConvertException
import io.ktor.server.application.*
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.PayloadTooLargeException
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.response.*

/** install: [StatusPages] */
internal fun Application.configureExceptions() {
    val flags: AppConfig.DevFlags by dependencies
    install(StatusPages) {
        val logger = logger("server: ExceptionRenderer")
        exception<Throwable> { call, cause ->
            val causes =
                if (flags.dumpCausesToLog || flags.sendStackTrace)
                    getCauses(cause)
                else
                    emptyList()

            when (cause) {
                is BadRequestException,
                is JsonConvertException,
                is UnsupportedOperationException,
                is IllegalArgumentException -> {
                    logger.debug("400: {}", cause.message)
                    if (flags.dumpCausesToLog)
                        causes.forEach { logger.debug("{}", it) }

                    call.respondText(
                        text = exceptionResponseText(400, cause, flags, causes),
                        status = HttpStatusCode.BadRequest,
                    )
                }

                is PayloadTooLargeException -> {
                    logger.debug("413: {}", cause.message)
                    call.respondText(
                        text = exceptionResponseText(413, cause, flags, causes),
                        status = HttpStatusCode.PayloadTooLarge,
                    )
                }

                is NoSuchElementException -> {
                    logger.debug("404: {}", cause.message)
                    if (flags.dumpCausesToLog)
                        causes.forEach { logger.debug("{}", it) }
                    call.respondText(
                        text = exceptionResponseText(404, cause, flags, causes),
                        status = HttpStatusCode.NotFound,
                    )
                }

                is AccessException -> {
                    logger.debug("403: {}", cause.message)
                    if (flags.dumpCausesToLog)
                        causes.forEach { logger.debug("{}", it) }
                    call.respondText(
                        text = exceptionResponseText(403, cause, flags, causes),
                        status = HttpStatusCode.Forbidden,
                    )
                }

                is AuthenticationFailure -> {
                    logger.debug("401: {}", cause.message)
                    if (flags.dumpCausesToLog)
                        causes.forEach { logger.debug("{}", it) }
                    call.respondText(
                        text = exceptionResponseText(401, cause, flags, causes),
                        status = HttpStatusCode.Unauthorized,
                    )
                }

                else -> {
                    logger.error("Caught unexpected exception", cause)
                    call.respondText(
                        text = exceptionResponseText(500, cause, flags, causes),
                        status = HttpStatusCode.InternalServerError,
                    )
                }
            }
        }
    }
}

internal class AuthenticationFailure(s: String = ""): RuntimeException(s)

private fun genericErrorMessage(rc: Int): String = when (rc) {
    400 -> "bad request"
    401 -> "unauthorized"
    403 -> "forbidden"
    404 -> "not found"
    413 -> "payload too large"
    else -> "internal server error"
}

/** Builds the response body for an error, exposing details only when [AppConfig.DevFlags.sendStackTrace] is set. */
internal fun exceptionResponseText(
    rc: Int,
    cause: Throwable,
    flags: AppConfig.DevFlags,
    causes: List<String> = if (flags.sendStackTrace) getCauses(cause) else emptyList(),
): String =
    if (!flags.sendStackTrace) {
        "$rc: ${genericErrorMessage(rc)}"
    } else buildString {
        append(rc)
        append(": ")
        appendLine(cause.message)
        causes.forEach(::appendLine)
    }

// Throwable.stackTraceToString() gives a full stack trace, which is uselessly noisy in a coroutine environment
private fun getCauses(exc: Throwable): List<String> = buildList {
    var ex = exc.cause
    while (ex != null && ex != ex.cause) {
        add("-> ${ex::class}")
        add("   message ${ex.message}")
        ex = ex.cause
    }
}