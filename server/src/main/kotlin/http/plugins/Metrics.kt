package com.moshy.drugcalc.server.http.plugins

import com.moshy.drugcalc.server.util.AppConfig
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.*
import io.ktor.server.metrics.micrometer.MicrometerMetrics
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.plugins.origin
import io.ktor.server.request.path
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.micrometer.core.instrument.binder.jvm.JvmCompilationMetrics
import io.micrometer.core.instrument.binder.jvm.JvmInfoMetrics
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import java.net.InetAddress
import java.net.UnknownHostException

internal const val METRICS_PATH = "/metrics"
private const val PROMETHEUS_CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8"

/** Install Prometheus metrics and the IP-whitelisted scrape endpoint when enabled. */
internal fun Application.configureMetrics() {
    val metricsConfig: AppConfig.Metrics by dependencies
    if (!metricsConfig.enabled)
        return
    val registry: PrometheusMeterRegistry by dependencies
    val whitelist = IpWhitelist(metricsConfig.ipWhitelist)

    install(MicrometerMetrics) {
        this.registry = registry
        meterBinders = meterBinders + listOf(JvmInfoMetrics(), JvmCompilationMetrics())
        distributionStatisticConfig = DistributionStatisticConfig.Builder()
            .percentilesHistogram(true)
            .percentiles(0.5, 0.9, 0.95, 0.99)
            .build()
        filter { call -> call.request.path().trimEnd('/') != METRICS_PATH }
    }

    routing {
        get(METRICS_PATH) {
            val remoteAddress = call.request.origin.remoteAddress
            if (!whitelist.allows(remoteAddress)) {
                call.respondText("forbidden", status = HttpStatusCode.Forbidden)
                return@get
            }
            call.respondText(registry.scrape(), ContentType.parse(PROMETHEUS_CONTENT_TYPE))
        }
    }
}

/** Matches remote IP addresses against a list of literal IPs and CIDR ranges. */
internal class IpWhitelist(entries: List<String>) {
    private val rules = entries
        .map(String::trim)
        .filter(String::isNotEmpty)
        .map(::parseRule)

    fun allows(remoteAddress: String): Boolean {
        val address = parseIp(remoteAddress) ?: return false
        return rules.any { it.matches(address) }
    }

    private fun parseRule(entry: String): CidrRule {
        val slash = entry.indexOf('/')
        val addressPart = if (slash < 0) entry else entry.substring(0, slash)
        val address = parseIp(addressPart)
            ?: throw IllegalArgumentException("invalid metrics ip whitelist entry: $entry")
        val prefixBits = if (slash < 0) {
            address.address.size * 8
        } else {
            entry.substring(slash + 1).toIntOrNull()
                ?: throw IllegalArgumentException("invalid metrics ip whitelist entry: $entry")
        }
        require(prefixBits in 0..address.address.size * 8) {
            "invalid metrics ip whitelist prefix: $entry"
        }
        return CidrRule(address.address, prefixBits)
    }

    private fun parseIp(value: String): InetAddress? {
        val candidate = value.trim()
            .removeSurrounding("[", "]")
            .substringBefore('%')
        if (candidate.isEmpty())
            return null
        val isIpv4 = IPV4.matches(candidate)
        val isIpv6 = ':' in candidate && IPV6.matches(candidate)
        if (!isIpv4 && !isIpv6)
            return null
        if (isIpv4 && candidate.split('.').any { it.toInt() !in 0..255 })
            return null
        return try {
            InetAddress.getByName(candidate)
        } catch (_: UnknownHostException) {
            null
        }
    }

    private class CidrRule(private val network: ByteArray, private val prefixBits: Int) {
        fun matches(address: InetAddress): Boolean {
            val bytes = address.address
            if (bytes.size != network.size)
                return false
            val fullBytes = prefixBits / 8
            for (i in 0 until fullBytes) {
                if (bytes[i] != network[i])
                    return false
            }
            val remainingBits = prefixBits % 8
            if (remainingBits == 0)
                return true
            val mask = (0xff shl (8 - remainingBits)) and 0xff
            return (bytes[fullBytes].toInt() and mask) == (network[fullBytes].toInt() and mask)
        }
    }

    private companion object {
        val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
        val IPV6 = Regex("""[0-9a-fA-F:.]+""")
    }
}
