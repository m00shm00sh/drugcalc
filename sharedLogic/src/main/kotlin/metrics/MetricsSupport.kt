package com.moshy.drugcalc.common.metrics

import com.sksamuel.aedile.core.Cache as AedileCache
import com.sksamuel.aedile.core.LoadingCache as AedileLoadingCache
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import io.micrometer.core.instrument.binder.cache.CaffeineCacheMetrics
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private enum class MeterKind {
    TIMER,
    COUNTER,
}

private data class MeterKey(
    val kind: MeterKind,
    val name: String,
    val tags: List<String>,
)

private val meterCaches: MutableMap<MeterRegistry, ConcurrentHashMap<MeterKey, Any>> =
    Collections.synchronizedMap(WeakHashMap())

private fun MeterRegistry.meterCache(): ConcurrentHashMap<MeterKey, Any> =
    synchronized(meterCaches) {
        meterCaches.getOrPut(this) { ConcurrentHashMap() }
    }

@PublishedApi
internal fun timerFor(
    registry: MeterRegistry,
    name: String,
    tags: Array<out String>,
    outcome: String,
): Timer {
    val key = MeterKey(MeterKind.TIMER, name, tags.toList() + listOf("outcome", outcome))
    return registry.meterCache().computeIfAbsent(key) {
        Timer.builder(name)
            .tags(*tags)
            .tag("outcome", outcome)
            .register(registry)
    } as Timer
}

@PublishedApi
internal fun counterFor(
    registry: MeterRegistry,
    name: String,
    tags: Array<out String>,
): Counter {
    val key = MeterKey(MeterKind.COUNTER, name, tags.toList())
    return registry.meterCache().computeIfAbsent(key) {
        Counter.builder(name)
            .tags(*tags)
            .register(registry)
    } as Counter
}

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
        timerFor(this, name, tags, outcome)
            .record(System.nanoTime() - start, TimeUnit.NANOSECONDS)
    }
}

fun MeterRegistry?.incrementCounter(name: String, vararg tags: String) {
    this ?: return
    counterFor(this, name, tags).increment()
}

fun MeterRegistry?.addCounter(name: String, amount: Double, vararg tags: String) {
    this ?: return
    counterFor(this, name, tags).increment(amount)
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
