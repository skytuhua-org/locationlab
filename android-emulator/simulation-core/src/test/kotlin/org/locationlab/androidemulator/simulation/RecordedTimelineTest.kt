package org.locationlab.androidemulator.simulation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.gpx.BoundedGpxParser
import org.locationlab.androidemulator.gpx.GpxPoint
import org.locationlab.androidemulator.gpx.GpxSegment
import org.locationlab.androidemulator.gpx.RecordedTimingResult
import org.locationlab.androidemulator.gpx.RecordedTimingValidator
import java.io.File

class RecordedTimelineTest {
    private val identity = SessionIdentity("sess-rec", "epoch-1", 1L, 0L)
    private val motion = MotionConfiguration(MotionProfile.CAR)

    @Test
    fun `preserves exact source duration, knots, and genuine dwells from fixture`() {
        val gpxBytes = File("../fixtures/gpx/timed-dwell.gpx").readBytes()
        val doc = BoundedGpxParser().parse(gpxBytes, "timed-dwell.gpx")
        val segment = doc.selectSegment(0, 0)!!

        val timeline = TimelineCompiler.compileGpxRecorded(
            identity = identity,
            gpxSegment = segment,
            motion = motion,
            seed = 42L,
        )
        assertEquals(20.0, timeline.totalTravelDurationSeconds, 1e-9)

        // Exact knot positions retained.
        val f0 = timeline.sample(0.0)
        assertEquals(0.0, f0.position.latitudeDegrees, 1e-12)
        assertEquals(0.0, f0.position.longitudeDegrees, 1e-12)

        // Mid-dwell at t = 5s: strictly stationary.
        val fDwell = timeline.sample(5.0)
        assertEquals(0.0, fDwell.speed.metersPerSecond, 1e-9)
        assertEquals(0.0, fDwell.accelerationEnuMps2.norm, 1e-9)
        assertEquals(0.0, fDwell.position.longitudeDegrees, 1e-12)

        // End knot at t = 20s.
        val fEnd = timeline.sample(20.0)
        assertEquals(0.001, fEnd.position.longitudeDegrees, 1e-12)
    }

    @Test
    fun `rejects missing timestamps without silently falling back to Dynamic`() {
        val untimed = GpxSegment(
            listOf(
                GpxPoint(GeoCoordinate(37.0, -122.0), timestampMillis = null),
                GpxPoint(GeoCoordinate(37.001, -122.0), timestampMillis = null),
            ),
        )
        assertThrows(TimelineCompileException::class.java) {
            TimelineCompiler.compileGpxRecorded(identity, untimed, motion, seed = 1L)
        }
    }

    @Test
    fun `fitter produces differentiable trajectory within tolerance and falls back to location-only on impossible dynamics`() {
        val t0 = 1_700_000_000_000L
        // Smooth straight run at 10 m/s for 30 s.
        val p0 = GeoCoordinate(37.0, -122.0)
        val p1 = Geodesy.direct(p0, 0.0, 100.0)
        val p2 = Geodesy.direct(p0, 0.0, 200.0)
        val p3 = Geodesy.direct(p0, 0.0, 300.0)
        val smoothSeg = GpxSegment(
            listOf(
                GpxPoint(p0, t0),
                GpxPoint(p1, t0 + 10_000L),
                GpxPoint(p2, t0 + 20_000L),
                GpxPoint(p3, t0 + 30_000L),
            ),
        )
        val valid = RecordedTimingValidator.validate(smoothSeg) as RecordedTimingResult.Valid
        val fit = RecordedPathFitter.fit(valid)
        assertTrue(fit is RecordedFitResult.Differentiable)
        val diff = fit as RecordedFitResult.Differentiable
        assertTrue(diff.maxObservedDepartureMeters <= RecordedPathFitter.DEFAULT_MAX_DEPARTURE_METERS)
        assertEquals(10.0, diff.sampleAtSourceTime(15.0).speedMps, 0.2)

        // Impossible supersonic jump in 0.1 s -> falls back to LocationOnlyFallback rather than clipping sensors.
        val teleportSeg = GpxSegment(
            listOf(
                GpxPoint(p0, t0),
                GpxPoint(Geodesy.direct(p0, 0.0, 500.0), t0 + 100L),
                GpxPoint(Geodesy.direct(p0, 0.0, 501.0), t0 + 200L),
            ),
        )
        val teleValid = RecordedTimingValidator.validate(teleportSeg) as RecordedTimingResult.Valid
        val teleFit = RecordedPathFitter.fit(teleValid)
        assertTrue(teleFit is RecordedFitResult.LocationOnlyFallback)
        assertFalse(teleFit.sensorsSupported)
        // Exact source knots still preserved in LocationOnlyFallback.
        assertEquals(p0, teleFit.sampleAtSourceTime(0.0).coordinate)
    }
}
