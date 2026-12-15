package com.moshy.drugcalc.common.metrics

import com.sksamuel.aedile.core.Cache as AedileCache
import com.sksamuel.aedile.core.LoadingCache as AedileLoadingCache
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import io.micrometer.core.instrument.binder.cache.CaffeineCacheMetrics
import java.util.concurrent.TimeUnit

/** Time a suspend operation and record success/error outcome when a registry is available. */
suspend inline fun <T> MeterRegistry?.recordDuration(
    name: String,
    vararg tags: String,
    block: suspend () -> T,
): T {
    if (this == null)
        return block()
    val start = System.nanoTime()
    var outcome = "error"
    try {
        val result = block()
        outcome = "success"
        return result
    } finally {
        Timer.builder(name)
            .tags(*tags)
            .tag("outcome", outcome)
            .register(this)
            .record(System.nanoTime() - start, TimeUnit.NANOSECONDS)
    }
}

fun MeterRegistry?.incrementCounter(name: String, vararg tags: String) {
    this ?: return
    Counter.builder(name)
        .tags(*tags)
        .register(this)
        .increment()
}

fun MeterRegistry?.addCounter(name: String, amount: Double, vararg tags: String) {
    this ?: return
    Counter.builder(name)
        .tags(*tags)
        .register(this)
        .increment(amount)
}

fun <K : Any, V> AedileCache<K, V>.bindMetrics(registry: MeterRegistry, name: String) {
    bindCaffeineCache(registry, underlying().synchronous(), name)
}

fun <K : Any, V> AedileLoadingCache<K, V>.bindMetrics(registry: MeterRegistry, name: String) {
    bindCaffeineCache(registry, underlying().synchronous(), name)
}

@Suppress("UNCHECKED_CAST")
private fun bindCaffeineCache(
    registry: MeterRegistry,
    cache: com.github.benmanes.caffeine.cache.Cache<*, *>,
    name: String,
) {
    CaffeineCacheMetrics(
        cache as com.github.benmanes.caffeine.cache.Cache<Any, Any>,
        name,
        emptyList(),
    ).bindTo(registry)
}
