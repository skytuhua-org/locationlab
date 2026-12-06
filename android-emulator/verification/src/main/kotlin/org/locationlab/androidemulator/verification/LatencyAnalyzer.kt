package org.locationlab.androidemulator.verification

import org.locationlab.androidemulator.domain.ChannelReceipt
import kotlin.math.ceil

data class LatencyReport(
    val sampleCount: Int,
    val minEndToEndMs: Double,
    val p50EndToEndMs: Double,
    val p95EndToEndMs: Double,
    val p99EndToEndMs: Double,
    val maxEndToEndMs: Double,
    val maxPlannedToSubmitMs: Double,
    val maxAckJitterMs: Double,
) {
    fun meetsBudget(maxP95Ms: Double = 50.0, maxP99Ms: Double = 100.0): Boolean =
        sampleCount > 0 && p95EndToEndMs <= maxP95Ms && p99EndToEndMs <= maxP99Ms
}

/**
 * Computes end-to-end planned -> submitted -> acknowledged latency percentiles and jitter
 * from recorded transport samples or channel receipts.
 */
object LatencyAnalyzer {
    fun analyzeSamples(samples: List<RecordedTransportSample>): LatencyReport {
        if (samples.isEmpty()) {
            return LatencyReport(0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        }
        val endToEndMs = samples.map { s ->
            ((s.acknowledgedAtHostNanos - s.plannedHostTimeNanos).coerceAtLeast(0L)) / 1_000_000.0
        }.sorted()
        val plannedToSubmitMs = samples.map { s ->
            ((s.submittedAtHostNanos - s.plannedHostTimeNanos).coerceAtLeast(0L)) / 1_000_000.0
        }
        return buildReport(endToEndMs, plannedToSubmitMs.maxOrNull() ?: 0.0)
    }

    fun analyzeReceipts(receipts: List<ChannelReceipt>): LatencyReport {
        if (receipts.isEmpty()) {
            return LatencyReport(0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        }
        val endToEndMs = receipts.map { r ->
            (((r.completedAtHostNanos ?: r.submittedAtHostNanos) - r.frame.plannedHostTimeNanos).coerceAtLeast(0L)) / 1_000_000.0
        }.sorted()
        val plannedToSubmitMs = receipts.map { r ->
            ((r.submittedAtHostNanos - r.frame.plannedHostTimeNanos).coerceAtLeast(0L)) / 1_000_000.0
        }
        return buildReport(endToEndMs, plannedToSubmitMs.maxOrNull() ?: 0.0)
    }

    private fun buildReport(sortedEndToEndMs: List<Double>, maxPlannedToSubmitMs: Double): LatencyReport {
        val minVal = sortedEndToEndMs.first()
        val maxVal = sortedEndToEndMs.last()
        return LatencyReport(
            sampleCount = sortedEndToEndMs.size,
            minEndToEndMs = minVal,
            p50EndToEndMs = percentile(sortedEndToEndMs, 0.50),
            p95EndToEndMs = percentile(sortedEndToEndMs, 0.95),
            p99EndToEndMs = percentile(sortedEndToEndMs, 0.99),
            maxEndToEndMs = maxVal,
            maxPlannedToSubmitMs = maxPlannedToSubmitMs,
            maxAckJitterMs = maxVal - minVal,
        )
    }

    private fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = (ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }
}
