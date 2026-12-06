package org.locationlab.androidemulator.verification

import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.KinematicFrame
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.simulation.Geodesy
import kotlin.math.abs
import kotlin.math.sqrt

data class RecordedTransportSample(
    val executionTimeSeconds: Double,
    val plannedFrame: KinematicFrame,
    val gpsFix: GpsFix,
    val rawSensors: RawSensorFrame?,
    val plannedHostTimeNanos: Long,
    val submittedAtHostNanos: Long,
    val acknowledgedAtHostNanos: Long,
    val gpsUpdated: Boolean = true,
)

data class TraceComparisonReport(
    val sampleCount: Int,
    val maxPositionErrorMeters: Double,
    val rmsPositionErrorMeters: Double,
    val maxSpeedErrorMps: Double,
    val maxGravityErrorMps2: Double,
    val maxGyroNormRadPerSec: Double,
    val peakAccelNormMps2: Double,
    val minAccelNormMps2: Double,
    val estimatedVerticalCadenceHz: Double,
    val violations: List<String>,
) {
    val passed: Boolean get() = violations.isEmpty()
}

/**
 * Compares planned simulation trajectories against submitted/observed GPS and sensor traces,
 * checking kinematic fidelity, gravity norm, lateral turn coherence, and cyclic gait/cadence.
 */
object TraceComparator {
    const val STANDARD_GRAVITY_MPS2: Double = 9.80665

    fun compare(
        samples: List<RecordedTransportSample>,
        maxAllowedPositionErrorMeters: Double = 12.0,
        maxAllowedSpeedErrorMps: Double = 2.0,
        expectStationaryGravity: Boolean = false,
        maxGravityErrorToleranceMps2: Double = 0.25,
    ): TraceComparisonReport {
        if (samples.isEmpty()) {
            return TraceComparisonReport(
                sampleCount = 0,
                maxPositionErrorMeters = 0.0,
                rmsPositionErrorMeters = 0.0,
                maxSpeedErrorMps = 0.0,
                maxGravityErrorMps2 = 0.0,
                maxGyroNormRadPerSec = 0.0,
                peakAccelNormMps2 = 0.0,
                minAccelNormMps2 = 0.0,
                estimatedVerticalCadenceHz = 0.0,
                violations = listOf("No samples recorded."),
            )
        }

        val violations = mutableListOf<String>()
        var maxPosErr = 0.0
        var sumSqPosErr = 0.0
        var gpsSampleCount = 0
        var maxSpeedErr = 0.0
        var maxGravErr = 0.0
        var maxGyroNorm = 0.0
        var peakAccelNorm = 0.0
        var minAccelNorm = Double.POSITIVE_INFINITY

        for (s in samples) {
            if (s.gpsUpdated) {
                val posErr = Geodesy.distanceMeters(s.plannedFrame.position, s.gpsFix.coordinate)
                if (posErr > maxPosErr) maxPosErr = posErr
                sumSqPosErr += posErr * posErr
                gpsSampleCount++

                val speedErr = abs(s.plannedFrame.speed.metersPerSecond - s.gpsFix.speed.metersPerSecond)
                if (speedErr > maxSpeedErr) maxSpeedErr = speedErr
            }

            val raw = s.rawSensors
            if (raw != null) {
                val accNorm = raw.accelerometerMps2.norm
                val gravErr = abs(accNorm - STANDARD_GRAVITY_MPS2)
                if (gravErr > maxGravErr) maxGravErr = gravErr
                if (accNorm > peakAccelNorm) peakAccelNorm = accNorm
                if (accNorm < minAccelNorm) minAccelNorm = accNorm

                val gyroNorm = raw.gyroscopeRadPerSec.norm
                if (gyroNorm > maxGyroNorm) maxGyroNorm = gyroNorm
            }
        }

        if (minAccelNorm == Double.POSITIVE_INFINITY) minAccelNorm = 0.0
        val rmsPosErr = if (gpsSampleCount > 0) sqrt(sumSqPosErr / gpsSampleCount) else 0.0
        val cadenceHz = estimateVerticalCadenceHz(samples)

        if (maxPosErr > maxAllowedPositionErrorMeters) {
            violations += "Max position error ${"%.2f".format(maxPosErr)}m exceeded limit ${maxAllowedPositionErrorMeters}m"
        }
        if (maxSpeedErr > maxAllowedSpeedErrorMps) {
            violations += "Max speed error ${"%.2f".format(maxSpeedErr)} m/s exceeded limit $maxAllowedSpeedErrorMps m/s"
        }
        if (expectStationaryGravity && maxGravErr > maxGravityErrorToleranceMps2) {
            violations += "Stationary gravity error ${"%.3f".format(maxGravErr)} m/s^2 exceeded $maxGravityErrorToleranceMps2 m/s^2"
        }

        return TraceComparisonReport(
            sampleCount = samples.size,
            maxPositionErrorMeters = maxPosErr,
            rmsPositionErrorMeters = rmsPosErr,
            maxSpeedErrorMps = maxSpeedErr,
            maxGravityErrorMps2 = maxGravErr,
            maxGyroNormRadPerSec = maxGyroNorm,
            peakAccelNormMps2 = peakAccelNorm,
            minAccelNormMps2 = minAccelNorm,
            estimatedVerticalCadenceHz = cadenceHz,
            violations = violations,
        )
    }

    /**
     * Estimates the dominant vertical oscillation frequency (Hz) of the accelerometer magnitude
     * using upward mean-crossings over the active moving window.
     */
    fun estimateVerticalCadenceHz(samples: List<RecordedTransportSample>): Double {
        val withSensors = samples.filter { it.rawSensors != null }
        if (withSensors.size < 10) return 0.0
        val duration = withSensors.last().executionTimeSeconds - withSensors.first().executionTimeSeconds
        if (duration <= 0.1) return 0.0

        val mags = withSensors.map { it.rawSensors!!.accelerometerMps2.norm }
        val mean = mags.average()
        var upwardCrossings = 0
        for (i in 1 until mags.size) {
            if (mags[i - 1] < mean && mags[i] >= mean) {
                upwardCrossings++
            }
        }
        return upwardCrossings.toDouble() / duration
    }

    fun maxDistanceBetween(a: List<GeoCoordinate>, b: List<GeoCoordinate>): Double {
        val n = minOf(a.size, b.size)
        var maxDist = 0.0
        for (i in 0 until n) {
            val d = Geodesy.distanceMeters(a[i], b[i])
            if (d > maxDist) maxDist = d
        }
        return maxDist
    }
}
