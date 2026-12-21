package com.moshy.drugcalc.server.http.plugins

import com.moshy.drugcalc.calc.calc.CalculationTimeoutException
import com.moshy.drugcalc.common.lazyPrintable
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
import java.util.Collections
import java.util.IdentityHashMap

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
                    val status = HttpStatusCode.BadRequest
                    logger.debug("{}", lazyPrintable { exceptionLogMessage(status, cause, flags) })

                    call.respondText(
                        text = exceptionResponseText(status, cause, flags, causes),
                        status = status,
                    )
                }

                is PayloadTooLargeException -> {
                    val status = HttpStatusCode.PayloadTooLarge
                    logger.debug("{}", lazyPrintable { exceptionLogMessage(status, cause, flags) })
                    call.respondText(
                        text = exceptionResponseText(status, cause, flags, causes),
                        status = status,
                    )
                }

                is NoSuchElementException -> {
                    val status = HttpStatusCode.NotFound
                    logger.debug("{}", lazyPrintable { exceptionLogMessage(status, cause, flags) })
                    call.respondText(
                        text = exceptionResponseText(status, cause, flags, causes),
                        status = status,
                    )
                }

                is AccessException -> {
                    val status = HttpStatusCode.Forbidden
                    logger.debug("{}", lazyPrintable { exceptionLogMessage(status, cause, flags) })
                    call.respondText(
                        text = exceptionResponseText(status, cause, flags, causes),
                        status = status,
                    )
                }

                is AuthenticationFailure -> {
                    val status = HttpStatusCode.Unauthorized
                    logger.debug("{}", lazyPrintable { exceptionLogMessage(status, cause, flags) })
                    call.respondText(
                        text = exceptionResponseText(status, cause, flags, causes),
                        status = status,
                    )
                }

                is CalculationTimeoutException -> {
                    val status = HttpStatusCode.RequestTimeout
                    logger.debug("{}", lazyPrintable { exceptionLogMessage(status, cause, flags) })
                    call.respondText(
                        text = exceptionResponseText(status, cause, flags, causes),
                        status = status,
                    )
                }

                else -> {
                    val status = HttpStatusCode.InternalServerError
                    logger.error("Caught unexpected exception", cause)
                    call.respondText(
                        text = exceptionResponseText(status, cause, flags, causes),
                        status = status,
                    )
                }
            }
        }
    }
}

internal class AuthenticationFailure(s: String = ""): RuntimeException(s)

private fun genericErrorMessage(rc: HttpStatusCode): String =
    when (rc) {
        HttpStatusCode.BadRequest -> "bad request"
        HttpStatusCode.Unauthorized -> "unauthorized"
        HttpStatusCode.Forbidden -> "forbidden"
        HttpStatusCode.NotFound -> "not found"
        HttpStatusCode.PayloadTooLarge -> "payload too large"
        HttpStatusCode.RequestTimeout -> "request timeout"
        else -> "internal server error"
    }

/** Formats a single debug log line including the unwound cause chain when [AppConfig.DevFlags.dumpCausesToLog] is set. */
internal fun exceptionLogMessage(
    rc: HttpStatusCode,
    cause: Throwable,
    flags: AppConfig.DevFlags,
): String = buildString {
    append(rc.value)
    append(": caused by ")
    append(cause.describe())
    if (flags.dumpCausesToLog) {
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        seen.add(cause)
        var ex = cause.cause
        while (ex != null && seen.add(ex)) {
            append("\n\tcaused by ")
            append(ex.describe())
            ex = ex.cause
        }
    }
}

private fun Throwable.describe(): String {
    val typeName = javaClass.simpleName.ifEmpty { javaClass.name }
    val detail = message
    return buildString {
        append(typeName)
        detail?.let { append(": ").append(it) }
    }
}

/** Builds the response body for an error, exposing details only when [AppConfig.DevFlags.sendStackTrace] is set. */
internal fun exceptionResponseText(
    rc: HttpStatusCode,
    cause: Throwable,
    flags: AppConfig.DevFlags,
    causes: List<String> = if (flags.sendStackTrace) getCauses(cause) else emptyList(),
): String =
    if (!flags.sendStackTrace) {
        "${rc.value}: ${genericErrorMessage(rc)}"
    } else buildString {
        append(rc.value)
        append(": ")
        appendLine(cause.message)
        causes.forEach(::appendLine)
    }

// Throwable.stackTraceToString() gives a full stack trace, which is uselessly noisy in a coroutine environment
private fun getCauses(exc: Throwable): List<String> = buildList {
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    seen.add(exc)
    var ex = exc.cause
    while (ex != null && seen.add(ex)) {
        add("-> ${ex::class}")
        add("   message ${ex.message}")
        ex = ex.cause
    }
}