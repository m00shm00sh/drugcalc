package com.moshy.drugcalc.server.http

import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO_ALL
import com.moshy.drugcalc.server.http.plugins.exceptionLogMessage
import com.moshy.drugcalc.server.http.plugins.exceptionResponseText
import com.moshy.drugcalc.server.http.util.postJson
import com.moshy.drugcalc.server.http.util.withServer
import com.moshy.drugcalc.server.util.AppConfig
import com.moshy.drugcalc.types.login.UserRequest
import io.ktor.client.request.get
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class ExceptionRenderingTest {
    @Test
    fun `error responses are generic when leak flags are disabled`() = withServer(
        RO_ALL,
        flags = AppConfig.DevFlags(httpDevMode = true),
    ) {
        postJson("/api/login") {
            setBody(UserRequest("missing", "wrong"))
        }.apply {
            assertEquals(HttpStatusCode.Unauthorized, status)
            assertEquals("401: unauthorized", bodyAsText())
        }
        get("/api/data/compounds/does-not-exist/-").apply {
            assertEquals(HttpStatusCode.NotFound, status)
            assertEquals("404: not found", bodyAsText())
        }
    }

    @Test
    fun `exception text hides messages and cause chains unless sendStackTrace is enabled`() {
        val cause = IllegalStateException(
            "SQL failed for secret_table: password mismatch",
            RuntimeException("inner secret detail"),
        )
        val generic = exceptionResponseText(HttpStatusCode.InternalServerError, cause, AppConfig.DevFlags())
        assertEquals("500: internal server error", generic)
        assertFalse("secret_table" in generic)
        assertFalse("inner secret detail" in generic)

        val logOnly = exceptionResponseText(
            HttpStatusCode.InternalServerError,
            cause,
            AppConfig.DevFlags(dumpCausesToLog = true),
        )
        assertEquals("500: internal server error", logOnly)

        val debug = exceptionResponseText(
            HttpStatusCode.InternalServerError,
            cause,
            AppConfig.DevFlags(sendStackTrace = true),
        )
        assertTrue("SQL failed for secret_table" in debug)
        assertTrue("inner secret detail" in debug)
    }

    @Test
    fun `debug log message preserves cause chain on one line-separated string`() {
        val cause = IllegalStateException(
            "bad request detail",
            RuntimeException("middle failure", IllegalArgumentException("root cause")),
        )

        val basic = exceptionLogMessage(HttpStatusCode.BadRequest, cause, AppConfig.DevFlags())
        assertEquals("400: caused by IllegalStateException: bad request detail", basic)

        val full = exceptionLogMessage(
            HttpStatusCode.BadRequest,
            cause,
            AppConfig.DevFlags(dumpCausesToLog = true),
        )
        assertEquals(
            "400: caused by IllegalStateException: bad request detail" +
                "\n\tcaused by RuntimeException: middle failure" +
                "\n\tcaused by IllegalArgumentException: root cause",
            full,
        )
    }

    @Test
    fun `application config defaults development and leak flags to false`() {
        val flags = AppConfig.config(emptyArray()).flags
        assertFalse(flags.httpDevMode)
        assertFalse(flags.allowDbClear)
        assertFalse(flags.sendStackTrace)
        assertFalse(flags.dumpCausesToLog)
        assertFalse(flags.allowEmptyDb)
    }
}
