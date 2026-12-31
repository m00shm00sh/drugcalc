package com.moshy.drugcalc.server.http

import com.moshy.drugcalc.calctest.DataControllerTestSupport
import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO_ALL
import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO as DC_RO
import com.moshy.drugcalc.calctest.DataControllerTestSupport.RoFlag
import com.moshy.ProxyMap
import com.moshy.drugcalc.server.http.util.*
import com.moshy.drugcalc.server.util.AppConfig
import com.moshy.drugcalc.types.dataentry.*
import com.moshy.drugcalc.types.login.UserRequest
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.hours

private fun rateLimit(num: Int) = AppConfig.Http.Limits.RateLimit(num, 1.hours)

private val limitsUsers = runBlocking { testingUserService() }
private val limitsJwtConfig = defaultJwtConfig()

private fun frequency(name: String) =
    FrequencyName(name) to FrequencyValue(listOf(1.hours))

private fun remainingTokens(headers: Headers): String? =
    headers["X-RateLimit-Remaining"]

internal class LimitsTest {

    @Test
    fun testClientRateLimit() = withServer(
        RO_ALL,
        limits = defaultTestLimits().copy(
            // only the first two requests from this client are allowed
            clientRateLimit = rateLimit(2),
        )
    ) {
        get("/api/data/compounds").apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("2", headers["X-RateLimit-Limit"])
        }
        assertEquals(HttpStatusCode.OK, get("/api/data/blends").status)
        get("/api/data/frequencies").apply {
            assertEquals(HttpStatusCode.TooManyRequests, status)
            assertNotNull(headers[HttpHeaders.RetryAfter], "rate-limited response should include Retry-After")
        }
    }

    @Test
    fun testGlobalRateLimit() = withServer(
        RO_ALL,
        limits = defaultTestLimits().copy(
            // the shared bucket allows only two requests in total
            globalRateLimit = rateLimit(2),
        )
    ) {
        // the shared bucket spans different endpoints
        assertEquals(HttpStatusCode.OK, get("/api/data/compounds").status)
        assertEquals(HttpStatusCode.OK, get("/api/data/blends").status)
        get("/api/data/frequencies").apply {
            assertEquals(HttpStatusCode.TooManyRequests, status)
            assertNotNull(headers[HttpHeaders.RetryAfter], "rate-limited response should include Retry-After")
        }
    }

    @Test
    fun testHeartbeatExcludedFromRateLimits() = withServer(
        RO_ALL,
        limits = defaultTestLimits().copy(
            // heartbeat must not consume either single token
            globalRateLimit = rateLimit(1),
            clientRateLimit = rateLimit(1),
        )
    ) {
        // heartbeat is neither blocked by nor consumes either bucket
        repeat(3) {
            assertEquals(HttpStatusCode.OK, get("/api").status)
        }
        assertEquals(HttpStatusCode.OK, get("/api/").status)
        // the first real API request consumes the single token from both buckets
        assertEquals(HttpStatusCode.OK, get("/api/data/compounds").status)
        assertEquals(HttpStatusCode.TooManyRequests, get("/api/data/blends").status)
        // heartbeat still works after both buckets are exhausted
        assertEquals(HttpStatusCode.OK, get("/api").status)
    }

    @Test
    fun testLoginRateLimit() = withServer(
        RO_ALL,
        limits = defaultTestLimits().copy(
            loginRateLimit = rateLimit(2),
        ),
    ) {
        postJson("/api/login") {
            setBody(UserRequest("missing", "wrong"))
        }.let { assertEquals(HttpStatusCode.Unauthorized, it.status) }
        postJson("/api/login") {
            setBody(UserRequest("missing", "wrong"))
        }.let { assertEquals(HttpStatusCode.Unauthorized, it.status) }
        postJson("/api/login") {
            setBody(UserRequest("missing", "wrong"))
        }.let { assertEquals(HttpStatusCode.TooManyRequests, it.status) }
    }

    @Test
    fun testBulkEndpointsConsumeItemSlots() = withServer(
        DC_RO(RoFlag.FORBID_CLEAR),
        limitsUsers,
        limitsJwtConfig,
        limits = defaultTestLimits().copy(
            clientRateLimit = rateLimit(100),
        ),
    ) {
        // login consumes one slot before the bulk operations below
        val adminJwt = loginAdmin(limitsUsers)

        postJson("/api/data/compounds") {
            bearerAuth(adminJwt)
            setBody(mapOf(
                CompoundName("bulk-a") to CompoundInfo(1.hours),
                CompoundName("bulk-b") to CompoundInfo(2.hours),
            ))
        }.apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("97", remainingTokens(headers))
        }

        postJson("/api/data/compounds/testosterone") {
            bearerAuth(adminJwt)
            setBody(mapOf(
                "bulk-variant-a" to CompoundInfo(1.hours),
                "bulk-variant-b" to CompoundInfo(2.hours),
            ))
        }.apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("95", remainingTokens(headers))
        }

        postJson("/api/data/blends") {
            bearerAuth(adminJwt)
            setBody(mapOf(
                BlendName("bulk-blend-a") to BlendValue(mapOf(
                    CompoundName("bulk-a") to 1.0,
                    CompoundName("bulk-b") to 1.0,
                )),
                BlendName("bulk-blend-b") to BlendValue(mapOf(
                    CompoundName("bulk-a") to 1.0,
                    CompoundName("bulk-b") to 2.0,
                )),
            ))
        }.apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("93", remainingTokens(headers))
        }

        postJson("/api/data/frequencies") {
            bearerAuth(adminJwt)
            setBody(mapOf(
                frequency("bulk-freq-a"),
                frequency("bulk-freq-b"),
                frequency("bulk-freq-c"),
            ))
        }.apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("90", remainingTokens(headers))
        }

        patchJson("/api/data/compounds") {
            bearerAuth(adminJwt)
            setBody(mapOf(
                CompoundName("bulk-a") to ProxyMap<CompoundInfo>("halfLife" to 3.hours),
                CompoundName("bulk-b") to ProxyMap<CompoundInfo>("halfLife" to 4.hours),
            ))
        }.apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("88", remainingTokens(headers))
        }

        postJson("/api/data") {
            bearerAuth(adminJwt)
            setBody(Data(
                compounds = mapOf(
                    CompoundName("bulk-import-a") to CompoundInfo(1.hours),
                    CompoundName("bulk-import-b") to CompoundInfo(2.hours),
                ),
                blends = mapOf(
                    BlendName("bulk-import-blend") to BlendValue(mapOf(
                        CompoundName("anavar") to 1.0,
                        CompoundName("arimidex") to 1.0,
                    )),
                ),
                frequencies = mapOf(
                    frequency("bulk-import-freq"),
                ),
            ))
        }.apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("84", remainingTokens(headers))
        }

        // ordinary single-item requests still cost one slot
        get("/api/data/compounds").apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("83", remainingTokens(headers))
        }
    }

    @Test
    fun testBulkRequestExceedingRemainingSlotsIsRejected() = withServer(
        DC_RO(RoFlag.FORBID_CLEAR),
        limitsUsers,
        limitsJwtConfig,
        limits = defaultTestLimits().copy(
            clientRateLimit = rateLimit(4),
            globalRateLimit = rateLimit(4),
        ),
    ) {
        // login consumes one of the four slots, leaving three
        val adminJwt = loginAdmin(limitsUsers)

        postJson("/api/data/frequencies") {
            bearerAuth(adminJwt)
            setBody(mapOf(
                frequency("bulk-reject-a"),
                frequency("bulk-reject-b"),
                frequency("bulk-reject-c"),
                frequency("bulk-reject-d"),
            ))
        }.apply {
            assertEquals(HttpStatusCode.TooManyRequests, status)
            assertNotNull(headers[HttpHeaders.RetryAfter], "rate-limited response should include Retry-After")
        }

        postJson("/api/data/frequencies") {
            bearerAuth(adminJwt)
            setBody(mapOf(
                frequency("bulk-fit-a"),
                frequency("bulk-fit-b"),
                frequency("bulk-fit-c"),
            ))
        }.apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("0", remainingTokens(headers))
        }

        get("/api/data/frequencies").apply {
            assertEquals(HttpStatusCode.TooManyRequests, status)
        }
    }

    @Test
    fun testZeroItemBulkRequestsConsumeOneSlot() = withServer(
        DC_RO(RoFlag.FORBID_CLEAR),
        limitsUsers,
        limitsJwtConfig,
        limits = defaultTestLimits().copy(
            clientRateLimit = rateLimit(3),
        ),
    ) {
        // login consumes one of the three slots, leaving two
        val adminJwt = loginAdmin(limitsUsers)

        repeat(2) { attempt ->
            postJson("/api/data/frequencies") {
                bearerAuth(adminJwt)
                setBody(emptyMap<FrequencyName, FrequencyValue>())
            }.apply {
                assertEquals(HttpStatusCode.BadRequest, status)
                assertEquals("${1 - attempt}", remainingTokens(headers))
            }
        }

        postJson("/api/data/frequencies") {
            bearerAuth(adminJwt)
            setBody(emptyMap<FrequencyName, FrequencyValue>())
        }.apply {
            assertEquals(HttpStatusCode.TooManyRequests, status)
        }
    }

    @Test
    fun testUnauthenticatedBulkRequestConsumesOnlyBaseSlot() = withServer(
        RO_ALL,
        limits = defaultTestLimits().copy(
            clientRateLimit = rateLimit(3),
        ),
    ) {
        postJson("/api/data/frequencies") {
            setBody(mapOf(
                frequency("unauth-a"),
                frequency("unauth-b"),
                frequency("unauth-c"),
            ))
        }.apply {
            assertEquals(HttpStatusCode.Unauthorized, status)
        }

        // only the pre-auth base slot was consumed, leaving two requests
        assertEquals(HttpStatusCode.OK, get("/api/data/compounds").status)
        assertEquals(HttpStatusCode.OK, get("/api/data/blends").status)
        assertEquals(HttpStatusCode.TooManyRequests, get("/api/data/frequencies").status)
    }

    @Test
    fun testExhaustedBucketRejectsBulkBeforeAuth() = withServer(
        RO_ALL,
        limits = defaultTestLimits().copy(
            clientRateLimit = rateLimit(1),
        ),
    ) {
        assertEquals(HttpStatusCode.OK, get("/api/data/compounds").status)
        postJson("/api/data/frequencies") {
            setBody(mapOf(
                frequency("after-exhaustion-a"),
                frequency("after-exhaustion-b"),
            ))
        }.apply {
            // rejected by the pre-auth base-slot check before authentication runs
            assertEquals(HttpStatusCode.TooManyRequests, status)
            assertNotNull(headers[HttpHeaders.RetryAfter])
        }
    }

    @Test
    fun testBulkDeleteConsumesItemSlots() = withServer(
        DC_RO(RoFlag.FORBID_CLEAR),
        limitsUsers,
        limitsJwtConfig,
        limits = defaultTestLimits().copy(
            clientRateLimit = rateLimit(DataControllerTestSupport.expectedFrequencyNames.size + 2),
        ),
    ) {
        // login consumes one slot; deleting all frequencies consumes one slot per frequency
        val adminJwt = loginAdmin(limitsUsers)
        delete("/api/data/frequencies") {
            bearerAuth(adminJwt)
        }.apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("1", remainingTokens(headers))
        }

        assertEquals(HttpStatusCode.OK, get("/api/data/frequencies").status)
        assertEquals(HttpStatusCode.TooManyRequests, get("/api/data/frequencies").status)
    }

    @Test
    fun testGlobalBulkRateLimitConsumesItemSlots() = withServer(
        DC_RO(RoFlag.FORBID_CLEAR),
        limitsUsers,
        limitsJwtConfig,
        limits = defaultTestLimits().copy(
            globalRateLimit = rateLimit(4),
        ),
    ) {
        // login consumes one of the four global slots, leaving three
        val adminJwt = loginAdmin(limitsUsers)

        postJson("/api/data/frequencies") {
            bearerAuth(adminJwt)
            setBody(mapOf(
                frequency("bulk-global-a"),
                frequency("bulk-global-b"),
                frequency("bulk-global-c"),
            ))
        }.apply {
            assertEquals(HttpStatusCode.OK, status)
        }

        // the bulk POST consumed all three remaining global slots
        get("/api/data/frequencies").apply {
            assertEquals(HttpStatusCode.TooManyRequests, status)
        }
    }


    @Test
    fun testDataReadPaginationConsumesReturnedItems() = withServer(
        RO_ALL,
        limits = defaultTestLimits().copy(
            maxPageSize = 2,
            dataReadRateLimit = rateLimit(10),
            globalDataReadRateLimit = rateLimit(10),
        ),
    ) {
        val expected = DataControllerTestSupport.expectedCompoundNames
        val from = expected.elementAt(expected.size - 2).value
        get("/api/data/compounds?from=$from&limit=2").apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("10", headers["X-RateLimit-Limit"])
            assertEquals("9", remainingTokens(headers))
        }
    }

    @Test
    fun testDataReadPaginationReservationRejectsBeforeReadingAndRefundsBase() = withServer(
        RO_ALL,
        limits = defaultTestLimits().copy(
            maxPageSize = 2,
            clientRateLimit = rateLimit(3),
            dataReadRateLimit = rateLimit(2),
            globalDataReadRateLimit = rateLimit(2),
        ),
    ) {
        assertEquals(HttpStatusCode.OK, get("/api/data/compounds?limit=1").status)
        get("/api/data/compounds?limit=2").apply {
            assertEquals(HttpStatusCode.TooManyRequests, status)
            assertEquals("2", headers["X-RateLimit-Limit"])
            assertEquals("0", remainingTokens(headers))
            assertNotNull(headers[HttpHeaders.RetryAfter])
        }
        assertEquals(HttpStatusCode.OK, get("/api/data/compounds?limit=1").status)
        assertEquals(HttpStatusCode.TooManyRequests, get("/api/data/compounds").status)
    }

    @Test
    fun testDataReadGlobalLimitAndNonPaginatedCounts() = withServer(
        RO_ALL,
        limits = defaultTestLimits().copy(
            maxPageSize = 2,
            dataReadRateLimit = rateLimit(100),
            globalDataReadRateLimit = rateLimit(2),
        ),
    ) {
        get("/api/data/frequencies.w").apply {
            assertEquals(HttpStatusCode.TooManyRequests, status)
            assertEquals("2", headers["X-RateLimit-Limit"])
            assertNotNull(headers[HttpHeaders.RetryAfter])
        }
        get("/api/data/compounds?limit=1").apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("2", headers["X-RateLimit-Limit"])
            assertEquals("1", remainingTokens(headers))
        }
        get("/api/data/compounds/anavar/-").apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("0", remainingTokens(headers))
        }
        assertEquals(HttpStatusCode.TooManyRequests, get("/api/data/compounds/anavar/-").status)
    }

    @Test
    fun testDataReadNotFoundRefundsReservation() = withServer(
        RO_ALL,
        limits = defaultTestLimits().copy(
            maxPageSize = 1,
            clientRateLimit = rateLimit(10),
            dataReadRateLimit = rateLimit(1),
            globalDataReadRateLimit = rateLimit(1),
        ),
    ) {
        assertEquals(
            HttpStatusCode.NotFound,
            get("/api/data/compounds/anavar/missing").status,
        )
        assertEquals(
            HttpStatusCode.OK,
            get("/api/data/compounds/anavar/-").status,
        )
    }

    @Test
    fun testDataReadAdminNopageChargesFullCollection() = withServer(
        RO_ALL,
        limitsUsers,
        limitsJwtConfig,
        limits = defaultTestLimits().copy(
            maxPageSize = 2,
            clientRateLimit = rateLimit(100),
            dataReadRateLimit = rateLimit(3),
            globalDataReadRateLimit = rateLimit(3),
        ),
    ) {
        val adminJwt = loginAdmin(limitsUsers)
        // non-admin nopage is ignored and costs only the returned page
        get("/api/data/compounds?nopage=true").apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("1", remainingTokens(headers))
        }
        // admin nopage costs the full list, which exceeds the bucket capacity
        get("/api/data/compounds?nopage=true") {
            bearerAuth(adminJwt)
        }.apply {
            assertEquals(HttpStatusCode.TooManyRequests, status)
            assertEquals("3", headers["X-RateLimit-Limit"])
            assertNotNull(headers[HttpHeaders.RetryAfter])
        }
    }

    @Test
    fun testRequestBodyLimit() = withServer(
        RO_ALL,
        limits = defaultTestLimits().copy(
            // small enough that the oversized request below is rejected
            requestBodyLimit = 64,
        )
    ) {
        testEndpoint<UserRequest, Unit>(
            Method.PostJson, "/api/login",
            reqBody = UserRequest("a".repeat(64), "b".repeat(64)),
            responseCode = HttpStatusCode.PayloadTooLarge,
            message = "{} (oversized request body)"
        )
        testEndpoint<UserRequest, Unit>(
            Method.PostJson, "/api/login",
            reqBody = UserRequest("no-such-user", "no-such-pass"),
            responseCode = HttpStatusCode.Unauthorized,
            message = "{} (request body within limit)"
        )
    }
}
