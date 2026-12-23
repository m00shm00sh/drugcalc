package com.moshy.drugcalc.server.http

import com.moshy.drugcalc.calc.calc.Evaluator
import com.moshy.drugcalc.calctest.DataControllerTestSupport.Companion.RO_ALL
import com.moshy.drugcalc.calctest.TestCalcLimits
import com.moshy.drugcalc.server.http.util.postJson
import com.moshy.drugcalc.server.http.util.withServer
import com.moshy.drugcalc.types.calccommand.*
import com.moshy.drugcalc.types.dataentry.FrequencyName
import io.ktor.client.request.setBody
import io.ktor.http.HttpStatusCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds

internal class CalcCancellationTest {
    @Test
    fun `calculation timeout returns 408 instead of 500`() = withServer(
        RO_ALL,
        evaluatorConfig = Evaluator.Config(nThreads = 1, timeout = 5.milliseconds),
        // This test deliberately exceeds production resource limits to reach the timeout path.
        calcLimits = TestCalcLimits.PERMISSIVE,
    ) {
        val request = CycleRequest(
            cycle = listOf(
                CycleDescription(
                    compoundOrBlend = "anavar",
                    dose = 100.0,
                    start = 0.days,
                    duration = 2_000_000.days,
                    freqName = FrequencyName("every day"),
                )
            ),
            config = com.moshy.ProxyMap(Config(tickDuration = 1.days)),
        )
        postJson("/api/calc") {
            setBody(request)
        }.apply {
            assertEquals(HttpStatusCode.RequestTimeout, status)
        }
    }
}
