package org.locationlab.androidemulator.gpx

import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpxLibraryItem
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

data class TimedKnot(
    val sourceIndex: Int,
    val coordinate: GeoCoordinate,
    val sourceTimeSeconds: Double,
    val absoluteTimestampMillis: Long,
    val elevationMeters: Double? = coordinate.altitudeMeters,
    val annotatedSpeedMps: Double? = null,
) {
    init {
        require(sourceIndex >= 0)
        require(sourceTimeSeconds.isFinite() && sourceTimeSeconds >= 0.0)
        require(annotatedSpeedMps == null || (annotatedSpeedMps.isFinite() && annotatedSpeedMps >= 0.0))
    }
}

data class DwellInterval(
    val startSourceSeconds: Double,
    val endSourceSeconds: Double,
    val coordinate: GeoCoordinate,
) {
    init {
        require(startSourceSeconds.isFinite() && startSourceSeconds >= 0.0)
        require(endSourceSeconds.isFinite() && endSourceSeconds > startSourceSeconds)
    }

    val durationSeconds: Double
        get() = endSourceSeconds - startSourceSeconds
}

enum class RecordedTimingErrorCode {
    EMPTY_SEGMENT,
    MISSING_TIMESTAMP,
    BACKWARD_TIMESTAMP,
    CONFLICTING_SAME_TIMESTAMP,
    DURATION_LIMIT_EXCEEDED,
}

enum class RecordedTimingDiagnosticCode {
    DUPLICATE_COLLAPSED,
    INCONSISTENT_SPEED_EXTENSION,
}

data class RecordedTimingDiagnostic(
    val code: RecordedTimingDiagnosticCode,
    val pointIndex: Int,
    val message: String,
)

sealed interface RecordedTimingResult {
    data class Valid(
        val knots: List<TimedKnot>,
        val collapsedDuplicateCount: Int,
        val dwellIntervals: List<DwellInterval>,
        val durationSeconds: Double,
        val diagnostics: List<RecordedTimingDiagnostic> = emptyList(),
    ) : RecordedTimingResult

    data class Invalid(
        val reason: RecordedTimingErrorCode,
        val message: String,
        val pointIndex: Int? = null,
        val diagnostics: List<RecordedTimingDiagnostic> = emptyList(),
    ) : RecordedTimingResult
}

object RecordedTimingValidator {
    private const val SAME_POSITION_DEGREES_EPS = 1e-12
    private const val SAME_ELEVATION_METERS_EPS = 1e-6
    private const val EARTH_MEAN_RADIUS_METERS = 6_371_008.8

    fun validate(
        segment: GpxSegment,
        maxDurationSeconds: Double = GpxLibraryItem.MAX_RECORDED_DURATION_SECONDS,
    ): RecordedTimingResult = validate(segment.points, maxDurationSeconds)

    fun validate(
        points: List<GpxPoint>,
        maxDurationSeconds: Double = GpxLibraryItem.MAX_RECORDED_DURATION_SECONDS,
    ): RecordedTimingResult {
        if (points.isEmpty()) {
            return RecordedTimingResult.Invalid(
                reason = RecordedTimingErrorCode.EMPTY_SEGMENT,
                message = "Recorded GPX segment contains no points.",
            )
        }

        val diagnostics = mutableListOf<RecordedTimingDiagnostic>()
        val firstTimestamp = points[0].timestampMillis
            ?: return RecordedTimingResult.Invalid(
                reason = RecordedTimingErrorCode.MISSING_TIMESTAMP,
                message = "Point 0 is missing a required timestamp for Recorded replay.",
                pointIndex = 0,
            )

        val knots = mutableListOf<TimedKnot>()
        val dwells = mutableListOf<DwellInterval>()
        var collapsedDuplicates = 0

        knots.add(
            TimedKnot(
                sourceIndex = 0,
                coordinate = points[0].coordinate,
                sourceTimeSeconds = 0.0,
                absoluteTimestampMillis = firstTimestamp,
                elevationMeters = points[0].elevationMeters,
                annotatedSpeedMps = points[0].speedMps,
            ),
        )

        var dwellStartSeconds: Double? = null
        var dwellCoordinate: GeoCoordinate? = null

        for (i in 1 until points.size) {
            val curr = points[i]
            val currTs = curr.timestampMillis
                ?: return RecordedTimingResult.Invalid(
                    reason = RecordedTimingErrorCode.MISSING_TIMESTAMP,
                    message = "Point $i is missing a required timestamp for Recorded replay.",
                    pointIndex = i,
                    diagnostics = diagnostics.toList(),
                )

            val prevKnot = knots.last()
            val dtMillis = currTs - prevKnot.absoluteTimestampMillis

            if (dtMillis < 0L) {
                return RecordedTimingResult.Invalid(
                    reason = RecordedTimingErrorCode.BACKWARD_TIMESTAMP,
                    message = "Point $i has a backward timestamp (${dtMillis}ms before previous point).",
                    pointIndex = i,
                    diagnostics = diagnostics.toList(),
                )
            }

            val samePosition = isSamePosition(prevKnot.coordinate, curr.coordinate, prevKnot.elevationMeters, curr.elevationMeters)

            if (dtMillis == 0L) {
                if (samePosition) {
                    collapsedDuplicates++
                    diagnostics.add(
                        RecordedTimingDiagnostic(
                            code = RecordedTimingDiagnosticCode.DUPLICATE_COLLAPSED,
                            pointIndex = i,
                            message = "Collapsed identical-position, identical-timestamp duplicate at point $i.",
                        ),
                    )
                    continue
                } else {
                    return RecordedTimingResult.Invalid(
                        reason = RecordedTimingErrorCode.CONFLICTING_SAME_TIMESTAMP,
                        message = "Point $i has a different position at the exact same timestamp as point ${prevKnot.sourceIndex}.",
                        pointIndex = i,
                        diagnostics = diagnostics.toList(),
                    )
                }
            }

            val currRelSeconds = (currTs - firstTimestamp) / 1000.0
            if (currRelSeconds > maxDurationSeconds) {
                return RecordedTimingResult.Invalid(
                    reason = RecordedTimingErrorCode.DURATION_LIMIT_EXCEEDED,
                    message = "Recorded trace duration ${currRelSeconds}s exceeds limit of ${maxDurationSeconds}s.",
                    pointIndex = i,
                    diagnostics = diagnostics.toList(),
                )
            }

            val dtSeconds = dtMillis / 1000.0
            if (samePosition) {
                if (dwellStartSeconds == null) {
                    dwellStartSeconds = prevKnot.sourceTimeSeconds
                    dwellCoordinate = prevKnot.coordinate
                }
            } else {
                if (dwellStartSeconds != null && dwellCoordinate != null) {
                    dwells.add(DwellInterval(dwellStartSeconds, prevKnot.sourceTimeSeconds, dwellCoordinate))
                    dwellStartSeconds = null
                    dwellCoordinate = null
                }
            }

            // Check speed extension consistency without overriding geometry.
            val annotatedSpeed = curr.speedMps
            if (annotatedSpeed != null) {
                val dist = approxHaversineMeters(prevKnot.coordinate, curr.coordinate)
                val impliedSpeed = dist / dtSeconds
                val tolerance = max(5.0, impliedSpeed * 0.5)
                if (abs(annotatedSpeed - impliedSpeed) > tolerance) {
                    diagnostics.add(
                        RecordedTimingDiagnostic(
                            code = RecordedTimingDiagnosticCode.INCONSISTENT_SPEED_EXTENSION,
                            pointIndex = i,
                            message = "Annotated speed ${annotatedSpeed} m/s disagrees with implied segment speed ${impliedSpeed} m/s.",
                        ),
                    )
                }
            }

            knots.add(
                TimedKnot(
                    sourceIndex = i,
                    coordinate = curr.coordinate,
                    sourceTimeSeconds = currRelSeconds,
                    absoluteTimestampMillis = currTs,
                    elevationMeters = curr.elevationMeters,
                    annotatedSpeedMps = curr.speedMps,
                ),
            )
        }

        if (dwellStartSeconds != null && dwellCoordinate != null) {
            dwells.add(DwellInterval(dwellStartSeconds, knots.last().sourceTimeSeconds, dwellCoordinate))
        }

        val durationSeconds = knots.last().sourceTimeSeconds
        return RecordedTimingResult.Valid(
            knots = knots.toList(),
            collapsedDuplicateCount = collapsedDuplicates,
            dwellIntervals = dwells.toList(),
            durationSeconds = durationSeconds,
            diagnostics = diagnostics.toList(),
        )
    }

    private fun isSamePosition(
        a: GeoCoordinate,
        b: GeoCoordinate,
        eleA: Double?,
        eleB: Double?,
    ): Boolean {
        if (abs(a.latitudeDegrees - b.latitudeDegrees) > SAME_POSITION_DEGREES_EPS) return false
        val dLon = abs(a.longitudeDegrees - b.longitudeDegrees)
        val wrappedDLon = minOf(dLon, abs(360.0 - dLon))
        if (wrappedDLon > SAME_POSITION_DEGREES_EPS) return false
        if (eleA != null && eleB != null && abs(eleA - eleB) > SAME_ELEVATION_METERS_EPS) return false
        return true
    }

    private fun approxHaversineMeters(a: GeoCoordinate, b: GeoCoordinate): Double {
        val lat1 = Math.toRadians(a.latitudeDegrees)
        val lat2 = Math.toRadians(b.latitudeDegrees)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.longitudeDegrees - a.longitudeDegrees)
        val h = sin(dLat / 2.0) * sin(dLat / 2.0) +
            cos(lat1) * cos(lat2) * sin(dLon / 2.0) * sin(dLon / 2.0)
        return 2.0 * EARTH_MEAN_RADIUS_METERS * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }
}
