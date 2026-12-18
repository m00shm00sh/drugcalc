package com.moshy.drugcalc.server.http.routing

import com.moshy.drugcalc.calc.calc.*
import com.moshy.drugcalc.calc.datacontroller.*
import com.moshy.drugcalc.types.calccommand.*
import com.moshy.drugcalc.server.http.routing.util.*
import com.moshy.proxymap.plus

import io.ktor.resources.Resource
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.routing.Route
import io.ktor.server.routing.openapi.describe
import io.ktor.utils.io.ExperimentalKtorApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@Resource("calc")
internal class CalcPostRoute

@OptIn(ExperimentalKtorApi::class)
internal fun Route.configureCalcRoutes() {
    val controller: DataController by dependencies
    val evaluator: Evaluator by dependencies
    post<CalcPostRoute, CycleRequest, CycleResult<XYList>> { _, req ->
        val resolved = controller.resolveNamesForCycle(req.cycle, req.data)
        val config = Config().run {
            req.config?.let { this + it } ?: this
        }
        val decoder = Decoder(config, resolved)
        val decodeContext = currentCoroutineContext()
        val toCalc = decoder.decode(req.cycle) { decodeContext.ensureActive() }

        val result = evaluator.evaluateCycle(toCalc, config)

        @Suppress("UNCHECKED_CAST") // upcast to force polymorphic-base serialization
        req.decode.decodeGivenConfig(result, config) as CycleResult<XYList>
    }.describe {
        summary = "Evaluate a cycle"
        description = "Evaluates a cycle given optional auxiliary data and config overrides"
    }
}
