package org.locationlab.androidemulator.simulation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.GeoCoordinate
import kotlin.math.PI
import kotlin.math.abs

class RoundedPathTest {
    @Test
    fun `bounds departure to at most 2 meters with finite curvature and tangent continuity`() {
        val p0 = GeoCoordinate(37.4200, -122.0840)
        val p1 = Geodesy.direct(p0, 0.0, 120.0) // North 120 m
        val p2 = Geodesy.direct(p1, PI / 2.0, 120.0) // Right 90 deg -> East 120 m

        val path = RoundedPath.build(listOf(p0, p1, p2), maxDepartureMeters = 2.0)
        assertTrue(path.maxObservedDepartureMeters <= 2.0 + 1e-6, "Departure=${path.maxObservedDepartureMeters}")
        assertTrue(path.totalLengthMeters > 200.0 && path.totalLengthMeters < 245.0)

        // Verify tangent continuity and finite curvature across dense samples.
        var prevCourse = path.sampleAtDistance(0.0).courseRadians
        var sawPositiveCurvature = false
        val steps = 400
        for (i in 1..steps) {
            val s = path.totalLengthMeters * i / steps.toDouble()
            val sample = path.sampleAtDistance(s)
            assertTrue(sample.curvaturePerMeter.isFinite())
            if (sample.curvaturePerMeter > 0.01) sawPositiveCurvature = true
            val dCourse = abs(Geodesy.shortestAngleDeltaRadians(prevCourse, sample.courseRadians))
            assertTrue(dCourse < 0.15, "Discontinuous tangent jump $dCourse rad at s=$s")
            prevCourse = sample.courseRadians
        }
        assertTrue(sawPositiveCurvature, "Expected positive curvature on right turn")
    }

    @Test
    fun `handles hairpin turns without infinite curvature or road chord shortcuts`() {
        val p0 = GeoCoordinate(37.4200, -122.0840)
        val p1 = Geodesy.direct(p0, 0.0, 100.0) // North 100 m
        val p2 = Geodesy.direct(p1, PI - 0.05, 100.0) // ~177 deg hairpin back South

        val path = RoundedPath.build(listOf(p0, p1, p2), maxDepartureMeters = 2.0)
        assertTrue(path.hairpinDistancesMeters.isNotEmpty(), "Expected hairpin to be detected")
        assertTrue(path.maxObservedDepartureMeters <= 2.0 + 1e-6)
        for (i in 0..200) {
            val sample = path.sampleAtDistance(path.totalLengthMeters * i / 200.0)
            assertTrue(sample.curvaturePerMeter.isFinite())
        }
    }

    @Test
    fun `handles antimeridian crossing continuously and rejects antipodal edges`() {
        val west = GeoCoordinate(0.0, 179.999)
        val east = GeoCoordinate(0.0, -179.999)
        val path = RoundedPath.build(listOf(west, east))

        // 0.002 degrees along equator is ~222.6 m, NOT ~40,000 km.
        assertEquals(222.6, path.totalLengthMeters, 5.0)
        val mid = path.sampleAtDistance(path.totalLengthMeters * 0.5)
        assertTrue(abs(abs(mid.coordinate.longitudeDegrees) - 180.0) < 0.01)

        // Antipodal points must be rejected.
        assertThrows(IllegalArgumentException::class.java) {
            Geodesy.inverse(GeoCoordinate(0.0, 0.0), GeoCoordinate(0.0, 180.0))
        }
    }
}
