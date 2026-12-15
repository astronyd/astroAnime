package io.github.astronyd.astroanime.core

import java.util.ArrayDeque

data class ProviderPerfSnapshot(
    val providerId: String,
    val successCount: Int,
    val failureCount: Int,
    val timeoutCount: Int,
    val medianLatencyMs: Long,
    val compositeScore: Double,
)

/**
 * Local-only privacy-safe provider latency & reliability aggregator.
 * Stores NO episode names, NO personal viewing history, NO tracking IDs, and NEVER leaves device.
 */
object ProviderPerfTracker {
    private const val MAX_SAMPLES = 20
    private const val TTL_MS = 7L * 24L * 3600L * 1000L

    private class ProviderBucket {
        var success = 0
        var failure = 0
        var timeout = 0
        val latencies = ArrayDeque<Long>(MAX_SAMPLES)
        var lastUpdatedMs = System.currentTimeMillis()
    }

    private val buckets = mutableMapOf<String, ProviderBucket>()

    fun recordSuccess(providerId: String, latencyMs: Long) {
        val now = System.currentTimeMillis()
        synchronized(buckets) {
            val b = getFreshBucket(providerId, now)
            b.success++
            if (b.latencies.size >= MAX_SAMPLES) b.latencies.removeFirst()
            b.latencies.addLast(latencyMs.coerceAtLeast(1L))
            b.lastUpdatedMs = now
        }
    }

    fun recordFailure(providerId: String, isTimeout: Boolean = false) {
        val now = System.currentTimeMillis()
        synchronized(buckets) {
            val b = getFreshBucket(providerId, now)
            if (isTimeout) b.timeout++ else b.failure++
            b.lastUpdatedMs = now
        }
    }

    fun snapshots(): List<ProviderPerfSnapshot> {
        val now = System.currentTimeMillis()
        synchronized(buckets) {
            return buckets.entries.mapNotNull { (id, b) ->
                if (now - b.lastUpdatedMs > TTL_MS) return@mapNotNull null
                val total = (b.success + b.failure + b.timeout).coerceAtLeast(1)
                val failRate = (b.failure + b.timeout * 1.5) / total.toDouble()
                val sorted = b.latencies.toList().sorted()
                val median = if (sorted.isEmpty()) 2500L else sorted[sorted.size / 2]
                // Require at least 2 observations before heavily promoting a provider as fastest
                val samplePenalty = if (b.success < 2) 800.0 else 0.0
                val score = median + failRate * 4500.0 + samplePenalty
                ProviderPerfSnapshot(
                    providerId = id,
                    successCount = b.success,
                    failureCount = b.failure,
                    timeoutCount = b.timeout,
                    medianLatencyMs = median,
                    compositeScore = score,
                )
            }.sortedBy { it.compositeScore }
        }
    }

    fun rankedProviderIds(policy: PreferredSourcePolicy, defaults: List<String>): List<String> {
        val snaps = snapshots()
        if (snaps.isEmpty()) return defaults
        val ordered = when (policy) {
            PreferredSourcePolicy.FASTEST -> snaps.sortedBy {
                val penalty = if (it.successCount < 2) 1500L else 0L
                it.medianLatencyMs + penalty
            }.map { it.providerId }
            PreferredSourcePolicy.MOST_RELIABLE -> snaps.sortedBy {
                val tot = (it.successCount + it.failureCount + it.timeoutCount).coerceAtLeast(1)
                val errRate = (it.failureCount + it.timeoutCount).toDouble() / tot.toDouble()
                errRate * 10_000.0 + it.medianLatencyMs * 0.1
            }.map { it.providerId }
            else -> snaps.map { it.providerId }
        }
        return (ordered + defaults).distinct()
    }

    fun reset() {
        synchronized(buckets) {
            buckets.clear()
        }
    }

    private fun getFreshBucket(providerId: String, now: Long): ProviderBucket {
        val existing = buckets[providerId]
        if (existing != null && now - existing.lastUpdatedMs <= TTL_MS) return existing
        return ProviderBucket().also { buckets[providerId] = it }
    }
}
