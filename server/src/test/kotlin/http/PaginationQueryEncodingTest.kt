package com.moshy.drugcalc.server.http

import com.moshy.drugcalc.calctest.DataControllerTestSupport.RoFlag
import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO as DC_RO
import com.moshy.drugcalc.server.http.util.*
import com.moshy.drugcalc.types.dataentry.FrequencyName
import com.moshy.drugcalc.types.dataentry.FrequencyValue
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLQueryComponent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.days

internal class PaginationQueryEncodingTest {
    private val users = runBlocking { testingUserService() }
    private val jwtConfig = defaultJwtConfig()

    @Test
    fun `from query parameter accepts strict query component encoding`() = runBlocking {
        withServer(DC_RO(RoFlag.FORBID_CLEAR), users, jwtConfig) {
            val token = loginAdmin(users)
            val special = FrequencyName("zzzz b+c/d?e&f=g:h,i;j@k\$l[m]n(o)p*q'r!s~t_u-v.w%x#y\"zü")
            val next = FrequencyName("zzzzzz")
            val body = mapOf(
                special to FrequencyValue(listOf(1.days)),
                next to FrequencyValue(listOf(1.days)),
            )
            postJson("/api/data/frequencies") {
                bearerAuth(token)
                setBody(body)
            }.apply {
                assertEquals(HttpStatusCode.OK, status, bodyAsText())
            }

            val encoded = special.value.encodeURLQueryComponent(
                spaceToPlus = true,
                encodeFull = true,
            )
            assertEquals(
                "zzzz+b%2Bc%2Fd%3Fe%26f%3Dg%3Ah%2Ci%3Bj%40k%24l%5Bm%5Dn%28o%29p%2Aq%27r%21s%7Et%5Fu%2Dv%2Ew%25x%23y%22z%C3%BC",
                encoded,
            )
            assertTrue("+" in encoded)

            get("/api/data/frequencies?from=$encoded&limit=1") {
                bearerAuth(token)
            }.apply {
                assertEquals(HttpStatusCode.OK, status, bodyAsText())
                val decoded = Json.decodeFromString<List<FrequencyName>>(bodyAsText())
                assertEquals(listOf(next), decoded)
            }
        }
    }
}
