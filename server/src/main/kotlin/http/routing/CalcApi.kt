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

@Resource("calc")
internal class CalcPostRoute

@OptIn(ExperimentalKtorApi::class)
internal fun Route.configureCalcRoutes() {
    val controller: DataController by dependencies
    val evaluator: Evaluator by dependencies
    val limits: CalcLimits by dependencies
    post<CalcPostRoute, CycleRequest, CycleResult<XYList>> { _, req ->
        val config = Config().run {
            req.config?.let { this + it } ?: this
        }
        validateCycleRequestLimits(req, config, limits)
        val resolved = controller.resolveNamesForCycle(req.cycle, req.data)
        val decoder = Decoder(config, resolved, limits = limits)
        val toCalc = decoder.decode(req.cycle)

        val result = evaluator.evaluateCycle(toCalc, config)

        @Suppress("UNCHECKED_CAST") // upcast to force polymorphic-base serialization
        req.decode.decodeGivenConfig(result, config) as CycleResult<XYList>
    }.describe {
        summary = "Evaluate a cycle"
        description = "Evaluates a cycle given optional auxiliary data and config overrides. " +
            "Requests exceeding configured resource limits are rejected with 400 Bad Request."
    }
}
