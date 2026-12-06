package org.locationlab.androidemulator.simulation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.TrafficStopEvent

class TrafficScheduleTest {
    @Test
    fun `enforces inclusive 5 to 40 second bounds, 100m min spacing, and seeded reproducibility`() {
        val p0 = GeoCoordinate(37.4200, -122.0840)
        val p1 = Geodesy.direct(p0, 0.0, 2000.0)
        val path = RoundedPath.build(listOf(p0, p1))
        val candidates = (100..1900 step 50).map { it.toDouble() } // closer than 100m to test spacing filter

        val stopsA = TrafficSchedule.planStops(
            path = path,
            motionProfile = MotionProfile.CAR,
            seed = 12345L,
            explicitCandidateDistancesMeters = candidates,
            config = TrafficScheduleConfig(selectionProbability = 0.5, minSpacingMeters = 100.0),
        )
        val stopsB = TrafficSchedule.planStops(
            path = path,
            motionProfile = MotionProfile.CAR,
            seed = 12345L,
            explicitCandidateDistancesMeters = candidates,
            config = TrafficScheduleConfig(selectionProbability = 0.5, minSpacingMeters = 100.0),
        )

        assertEquals(stopsA, stopsB, "Traffic schedule must be deterministic for the same seed")
        assertTrue(stopsA.isNotEmpty(), "Expected at least one selected stop")
        for (stop in stopsA) {
            assertTrue(stop.durationSeconds in TrafficStopEvent.MIN_DURATION_SECONDS..TrafficStopEvent.MAX_DURATION_SECONDS)
        }
        for (i in 1 until stopsA.size) {
            val spacing = stopsA[i].distanceAlongPathMeters - stopsA[i - 1].distanceAlongPathMeters
            assertTrue(spacing >= 100.0 - 1e-9, "Stops spaced $spacing m < 100 m")
        }
    }

    @Test
    fun `preserves identical stop locations and wall-clock durations across rate changes and outputs stationary frames during dwell`() {
        val p0 = GeoCoordinate(37.4200, -122.0840)
        val p1 = Geodesy.direct(p0, 0.0, 600.0)
        val candidates = listOf(200.0, 400.0)
        val cfg = TrafficScheduleConfig(selectionProbability = 1.0, minSpacingMeters = 100.0)
        val id = SessionIdentity("sess-traffic", "epoch-1", 1L, 0L)
        val motion = MotionConfiguration(MotionProfile.CAR)

        val timeline1x = TimelineCompiler.compileDrive(
            identity = id,
            routeVertices = listOf(p0, p1),
            motion = motion,
            seed = 99L,
            requestedRate = PlaybackRate.ONE_X,
            explicitTrafficCandidates = candidates,
            trafficConfig = cfg,
        )
        val timeline4x = TimelineCompiler.compileDrive(
            identity = id,
            routeVertices = listOf(p0, p1),
            motion = motion,
            seed = 99L,
            requestedRate = PlaybackRate.of(4.0),
            explicitTrafficCandidates = candidates,
            trafficConfig = cfg,
        )

        assertEquals(2, timeline1x.trafficStops.size)
        assertEquals(timeline1x.trafficStops.map { it.distanceAlongPhaseMeters }, timeline4x.trafficStops.map { it.distanceAlongPhaseMeters })
        assertEquals(timeline1x.trafficStops.map { it.durationSeconds }, timeline4x.trafficStops.map { it.durationSeconds })

        // During dwell: velocity = 0, accel = 0, and synthesized sensors are STATIONARY.
        val firstStop = timeline1x.trafficStops.first()
        val midDwellT = firstStop.startExecutionSeconds + firstStop.durationSeconds * 0.5
        val frame = timeline1x.sample(midDwellT)
        assertTrue(frame.isStationary)
        assertEquals(0.0, frame.speed.metersPerSecond, 1e-9)
        val sensors = SensorSynthesizer.synthesize(frame, motion, seed = 99L)
        assertEquals(MotionProfile.STATIONARY, sensors.effectiveProfile)
        assertEquals(SensorSynthesizer.GRAVITY_MPS2, sensors.raw.accelerometerMps2.z, 1e-6)
        assertEquals(0.0, sensors.raw.gyroscopeRadPerSec.norm, 1e-9)
    }
}
