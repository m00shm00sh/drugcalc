package com.moshy.drugcalc.server.http

import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO_ALL
import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO_NONE
import com.moshy.drugcalc.commontest.assertContains
import com.moshy.drugcalc.server.http.util.*
import com.moshy.drugcalc.server.util.AppConfig
import com.moshy.drugcalc.types.calccommand.CycleDescription
import com.moshy.drugcalc.types.calccommand.CycleRequest
import com.moshy.drugcalc.types.dataentry.CompoundBase
import com.moshy.drugcalc.types.dataentry.FrequencyName
import com.moshy.drugcalc.types.login.UserRequest
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

internal class MetricsTest {
    @Test
    fun `metrics endpoint enforces whitelist and is exempt from rate limiting`() = withServer(
        RO_ALL,
        limits = defaultTestLimits().copy(
            globalRateLimit = AppConfig.Http.Limits.RateLimit(1, 1.hours),
            clientRateLimit = AppConfig.Http.Limits.RateLimit(1, 1.hours),
        ),
        metrics = AppConfig.Metrics(enabled = true, ipWhitelist = listOf("127.0.0.1")),
    ) {
        assertEquals(HttpStatusCode.OK, get("/api").status)

        val allowed = get("/metrics") {
            header(HttpHeaders.XForwardedFor, "127.0.0.1")
        }
        assertEquals(HttpStatusCode.OK, allowed.status)
        val body = allowed.bodyAsText()
        assertContains("jvm_memory_used_bytes", body)
        assertContains("ktor_http_server_requests_seconds", body)

        repeat(2) {
            val scrape = get("/metrics") {
                header(HttpHeaders.XForwardedFor, "127.0.0.1")
            }
            assertEquals(HttpStatusCode.OK, scrape.status)
        }

        val denied = get("/metrics") {
            header(HttpHeaders.XForwardedFor, "192.0.2.10")
        }
        assertEquals(HttpStatusCode.Forbidden, denied.status)
    }

    @Test
    fun `metrics endpoint is absent when disabled`() = withServer(RO_ALL) {
        assertEquals(HttpStatusCode.NotFound, get("/metrics").status)
    }

    @Test
    fun `application and dependency metrics are exported`() {
        val registry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
        val users = runBlocking { testingUserService() }
        withServer(
            RO_NONE,
            userService = users,
            metrics = AppConfig.Metrics(enabled = true, ipWhitelist = listOf("127.0.0.1")),
            meterRegistry = registry,
        ) {
            testEndpoint<Unit, List<CompoundBase>>(Method.GetJson, "/api/data/compounds")

            val day = 1.days
            testEndpoint<CycleRequest, Unit>(
                Method.PostJson,
                "/api/calc",
                reqBody = CycleRequest(
                    cycle = listOf(
                        CycleDescription(
                            compoundOrBlend = "anavar",
                            dose = 100.0,
                            start = 0.days,
                            duration = day,
                            freqName = FrequencyName("every day"),
                        )
                    )
                ),
            )

            postJson("/api/login") {
                setBody(UserRequest("missing", "wrong"))
            }.apply {
                assertEquals(HttpStatusCode.Unauthorized, status)
            }

            val adminJwt = loginAdmin(users)
            testEndpoint<Unit, Unit>(
                Method.Delete,
                "/api/data",
                { bearerAuth(adminJwt) },
            )

            val body = get("/metrics") {
                header(HttpHeaders.XForwardedFor, "127.0.0.1")
            }.bodyAsText()
            for (metric in listOf(
                "drugcalc_calc_evaluate_seconds",
                "drugcalc_calc_cycles_total",
                "drugcalc_auth_login_total",
                "drugcalc_data_mutation_seconds",
                "drugcalc_db_operation_seconds",
                "cache_gets_total",
                "hikaricp_connections",
            )) {
                assertTrue(metric in body, "missing metric $metric")
            }
        }
    }
}
