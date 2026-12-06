package org.locationlab.androidemulator.gpx

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.GeoCoordinate

class RecordedTimingValidatorTest {
    @Test
    fun `collapses identical-position identical-time duplicates and preserves genuine dwells`() {
        val t0 = 1_700_000_000_000L
        val pts = listOf(
            GpxPoint(GeoCoordinate(0.0, 0.0), timestampMillis = t0),
            GpxPoint(GeoCoordinate(0.0, 0.0), timestampMillis = t0), // duplicate -> collapse
            GpxPoint(GeoCoordinate(0.0, 0.0), timestampMillis = t0 + 10_000L), // genuine dwell
            GpxPoint(GeoCoordinate(0.0, 0.001), timestampMillis = t0 + 20_000L),
        )
        val result = RecordedTimingValidator.validate(pts)
        assertTrue(result is RecordedTimingResult.Valid)
        val valid = result as RecordedTimingResult.Valid
        assertEquals(3, valid.knots.size)
        assertEquals(1, valid.collapsedDuplicateCount)
        assertEquals(1, valid.dwellIntervals.size)
        assertEquals(10.0, valid.dwellIntervals[0].durationSeconds, 1e-9)
        assertEquals(20.0, valid.durationSeconds, 1e-9)
    }

    @Test
    fun `rejects missing timestamps, backward timestamps, and conflicting same-time positions`() {
        val t0 = 1_700_000_000_000L

        val missing = RecordedTimingValidator.validate(
            listOf(
                GpxPoint(GeoCoordinate(0.0, 0.0), timestampMillis = t0),
                GpxPoint(GeoCoordinate(0.0, 0.001), timestampMillis = null),
            ),
        )
        assertEquals(RecordedTimingErrorCode.MISSING_TIMESTAMP, (missing as RecordedTimingResult.Invalid).reason)

        val backward = RecordedTimingValidator.validate(
            listOf(
                GpxPoint(GeoCoordinate(0.0, 0.0), timestampMillis = t0 + 5_000L),
                GpxPoint(GeoCoordinate(0.0, 0.001), timestampMillis = t0),
            ),
        )
        assertEquals(RecordedTimingErrorCode.BACKWARD_TIMESTAMP, (backward as RecordedTimingResult.Invalid).reason)

        val conflicting = RecordedTimingValidator.validate(
            listOf(
                GpxPoint(GeoCoordinate(0.0, 0.0), timestampMillis = t0),
                GpxPoint(GeoCoordinate(0.0, 0.001), timestampMillis = t0),
            ),
        )
        assertEquals(RecordedTimingErrorCode.CONFLICTING_SAME_TIMESTAMP, (conflicting as RecordedTimingResult.Invalid).reason)
    }

    @Test
    fun `flags contradictory speed extensions as diagnostic without altering geometry`() {
        val t0 = 1_700_000_000_000L
        val pts = listOf(
            GpxPoint(GeoCoordinate(0.0, 0.0), timestampMillis = t0, speedMps = 0.0),
            GpxPoint(GeoCoordinate(0.0, 0.0001), timestampMillis = t0 + 10_000L, speedMps = 50.0), // ~1.1 m/s actual
        )
        val valid = RecordedTimingValidator.validate(pts) as RecordedTimingResult.Valid
        assertTrue(valid.diagnostics.any { it.code == RecordedTimingDiagnosticCode.INCONSISTENT_SPEED_EXTENSION })
    }
}
