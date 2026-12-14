package com.nexora.backend.application.health

enum class HealthStatus(val wireValue: String) {
    OK("ok"),
    NOT_READY("not_ready"),
}

data class HealthCheckResult(
    val status: HealthStatus,
)

fun interface ReadinessCheck {
    suspend fun check(): HealthCheckResult
}

data class LivenessReport(
    val status: String,
)

data class ReadinessReport(
    val status: String,
    val service: String,
    val environment: String,
    val checks: Map<String, String>,
)

data class ReadinessEvaluation(
    val ready: Boolean,
    val report: ReadinessReport,
)

/**
 * Supabase Auth project reference derived from the configured issuer, without secrets:
 * `https://<ref>.supabase.co/auth/v1` gives `<ref>`, a loopback issuer gives `local`, anything else its host.
 */
fun authProjectReference(issuer: String?): String? {
    val host = issuer?.let { runCatching { java.net.URI(it).host }.getOrNull() }?.lowercase() ?: return null
    // Only the 20-character Supabase project ref is published; other issuers (local GoTrue, custom
    // domains) omit the field so demo scripts never match a profile by accident.
    return host.removeSuffix(".supabase.co").takeIf { host.endsWith(".supabase.co") && it.matches(Regex("[a-z0-9]{20}")) }
}

/**
 * [info] entries are static, non-secret facts published next to the readiness checks
 * (for example `authProject`); they never affect readiness.
 */
class HealthService(
    private val serviceName: String,
    private val environment: String,
    private val readinessChecks: Map<String, ReadinessCheck> = emptyMap(),
    private val info: Map<String, String> = emptyMap(),
) {
    fun liveness(): LivenessReport = LivenessReport(status = HealthStatus.OK.wireValue)

    suspend fun readiness(): ReadinessEvaluation {
        val evaluated = linkedMapOf<String, String>()
        var allReady = true
        for ((name, check) in readinessChecks) {
            val result = try {
                check.check()
            } catch (_: Exception) {
                HealthCheckResult(HealthStatus.NOT_READY)
            }
            evaluated[name] = result.status.wireValue
            if (result.status != HealthStatus.OK) {
                allReady = false
            }
        }

        info.forEach { (name, value) -> evaluated.putIfAbsent(name, value) }
        val overallStatus = if (allReady) "ready" else HealthStatus.NOT_READY.wireValue
        return ReadinessEvaluation(
            ready = allReady,
            report = ReadinessReport(
                status = overallStatus,
                service = serviceName,
                environment = environment,
                checks = evaluated,
            ),
        )
    }
}
