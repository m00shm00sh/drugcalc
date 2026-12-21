package com.moshy.drugcalc.calc.calc

import kotlin.time.Duration

/** Thrown when a calculation exceeds the evaluator's configured time budget. */
class CalculationTimeoutException(
    val timeout: Duration,
    cause: Throwable? = null,
) : RuntimeException("calculation exceeded timeout of $timeout", cause)
