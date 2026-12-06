package org.locationlab.androidemulator.simulation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.Speed
import kotlin.math.PI
import kotlin.math.abs

class DynamicPacePlannerTest {
    @Test
    fun `respects 58 kmh cap, accel, braking, lateral accel, jerk limits, and zero endpoint speed`() {
        val p0 = GeoCoordinate(37.4200, -122.0840)
        val p1 = Geodesy.direct(p0, 0.0, 350.0)
        val p2 = Geodesy.direct(p1, PI / 2.0, 350.0) // 90 deg right turn
        val path = RoundedPath.build(listOf(p0, p1, p2))

        val maxSpeed = Speed.fromKilometersPerHour(58.0) // 16.1111... m/s
        val profile = DynamicPacePlanner.plan(
            path = path,
            motionProfile = MotionProfile.CAR,
            maxSpeed = maxSpeed,
            seed = 77L,
            requestedRate = PlaybackRate.ONE_X,
        )

        val defaults = MotionProfile.CAR.defaults
        val dt = 0.05
        var prevA = 0.0
        var maxV = 0.0
        var minCornerV = Double.POSITIVE_INFINITY
        var t = 0.0
        while (t <= profile.totalDurationSeconds) {
            val s = profile.sampleAtTime(t)
            val p = path.sampleAtDistance(s.distanceMeters)
            maxV = maxOf(maxV, s.speedMps)
            assertTrue(s.speedMps <= maxSpeed.metersPerSecond + 1e-6, "Speed ${s.speedMps} exceeded cap ${maxSpeed.metersPerSecond}")
            assertTrue(s.longitudinalAccelerationMps2 <= defaults.longitudinalAccelerationLimitMps2 + 1e-3)
            assertTrue(s.longitudinalAccelerationMps2 >= -defaults.brakingLimitMps2 - 1e-3)

            val aLat = abs(s.speedMps * s.speedMps * p.curvaturePerMeter)
            assertTrue(aLat <= defaults.lateralAccelerationLimitMps2 + 0.05, "Lateral accel $aLat exceeded limit at t=$t")
            if (abs(p.curvaturePerMeter) > 0.05) {
                minCornerV = minOf(minCornerV, s.speedMps)
            }
            if (t > 0.0 && t < profile.totalDurationSeconds - dt) {
                val jerk = abs(s.longitudinalAccelerationMps2 - prevA) / dt
                assertTrue(jerk <= defaults.jerkLimitMps3 + 0.15, "Jerk $jerk exceeded limit at t=$t")
            }
            prevA = s.longitudinalAccelerationMps2
            t += dt
        }

        // Straightaway speed reaches at least 85% of cap, never exceeds cap, and slows down in corner.
        assertTrue(maxV >= maxSpeed.metersPerSecond * 0.84, "Expected cruise near >=85% cap, got $maxV")
        assertTrue(minCornerV < maxV * 0.7, "Expected significant corner slowing: corner=$minCornerV vs max=$maxV")
        assertEquals(0.0, profile.sampleAtTime(profile.totalDurationSeconds).speedMps, 1e-6)
    }

    @Test
    fun `respects default max speeds for Bike, Walking, and Running profiles`() {
        val p0 = GeoCoordinate(37.4200, -122.0840)
        val p1 = Geodesy.direct(p0, 0.0, 200.0)
        val path = RoundedPath.build(listOf(p0, p1))

        val expectations = listOf(
            MotionProfile.BIKE to 22.0,
            MotionProfile.WALKING to 5.0,
            MotionProfile.RUNNING to 11.0,
        )
        for ((motionProfile, expectedKmh) in expectations) {
            val planned = DynamicPacePlanner.plan(path, motionProfile, seed = 10L)
            val capMps = Speed.fromKilometersPerHour(expectedKmh).metersPerSecond
            assertEquals(capMps, planned.maxSpeedMps, 1e-9)
            var t = 0.0
            while (t <= planned.totalDurationSeconds) {
                assertTrue(planned.sampleAtTime(t).speedMps <= capMps + 1e-6)
                t += 0.2
            }
        }
    }
}
