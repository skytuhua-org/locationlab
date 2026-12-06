package org.locationlab.androidemulator.simulation

import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.KinematicFrame
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.NoiseProfile
import kotlin.math.PI
import kotlin.math.abs

data class GpsObservationOutput(
    val fix: GpsFix,
    val trueCoordinate: GeoCoordinate,
    val lateralErrorMeters: Double,
)

/**
 * Measurement-level GPS observation model. Applies seeded colored lateral wander AFTER
 * trajectory generation so wander is never differentiated into inertial acceleration or yaw.
 * Fades error smoothly to zero at terminal arrivals and restoration boundaries.
 */
object GpsObservationModel {
    private const val CORRELATION_SECONDS = 3.0
    private const val FADE_WINDOW_SECONDS = 2.0

    fun observe(
        frame: KinematicFrame,
        motion: MotionConfiguration,
        seed: Long,
        remainingToArrivalSeconds: Double? = null,
        satellites: Int = 8,
    ): GpsObservationOutput {
        val bearingDeg = Math.toDegrees(frame.courseRadians).let { deg ->
            val mod = deg % 360.0
            if (mod < 0.0) mod + 360.0 else if (mod >= 360.0) 0.0 else mod
        }

        val lateralError = if (motion.noise == NoiseProfile.DETERMINISTIC || frame.isStationary || frame.speed.metersPerSecond < 0.05) {
            0.0
        } else {
            val fadeFactor = if (remainingToArrivalSeconds != null) {
                (remainingToArrivalSeconds / FADE_WINDOW_SECONDS).coerceIn(0.0, 1.0)
            } else {
                1.0
            }
            val defaults = motion.profile.defaults
            val rawOffset = SeededNoise.smoothColoredNoise(
                seed = seed,
                stream = NoiseStream.GPS_WANDER,
                timeSeconds = frame.executionTimeSeconds,
                correlationSeconds = CORRELATION_SECONDS,
                rms = defaults.gpsLateralErrorRmsMeters,
                bound = defaults.gpsLateralErrorBoundMeters,
                axisIndex = 0,
            )
            (rawOffset * fadeFactor).coerceIn(-defaults.gpsLateralErrorBoundMeters, defaults.gpsLateralErrorBoundMeters)
        }

        val reportedCoordinate = if (abs(lateralError) <= 1e-6) {
            frame.position
        } else {
            // Displace perpendicular to course (right when lateralError > 0, left when < 0).
            val offsetBearing = if (lateralError >= 0.0) {
                Geodesy.normalizeCourseRadians(frame.courseRadians + PI / 2.0)
            } else {
                Geodesy.normalizeCourseRadians(frame.courseRadians - PI / 2.0)
            }
            Geodesy.direct(
                from = frame.position,
                bearingRadians = offsetBearing,
                distanceMeters = abs(lateralError),
                provenance = CoordinateProvenance.SIMULATED,
            )
        }

        val fix = GpsFix(
            coordinate = reportedCoordinate,
            speed = frame.speed,
            bearingDegrees = bearingDeg,
            satellites = satellites,
        )
        return GpsObservationOutput(
            fix = fix,
            trueCoordinate = frame.position,
            lateralErrorMeters = lateralError,
        )
    }
}
