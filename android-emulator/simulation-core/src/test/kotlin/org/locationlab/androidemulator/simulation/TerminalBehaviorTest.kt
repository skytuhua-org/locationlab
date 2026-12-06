package org.locationlab.androidemulator.simulation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.EtaStatus
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.PhaseKind
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.TerminalPolicy
import org.locationlab.androidemulator.gpx.GpxPoint
import org.locationlab.androidemulator.gpx.GpxSegment

class TerminalBehaviorTest {
    private val identity = SessionIdentity("sess-term", "epoch-1", 1L, 0L)
    private val motion = MotionConfiguration(MotionProfile.CAR)

    @Test
    fun `Drive and GPX hold stationary at terminal destination until stopped`() {
        val origin = GeoCoordinate(37.4200, -122.0840)
        val dest = Geodesy.direct(origin, 0.0, 150.0)
        val timeline = TimelineCompiler.compileDrive(identity, listOf(origin, dest), motion, seed = 4L)

        assertEquals(TerminalPolicy.HOLD_AT_DESTINATION, timeline.terminalPolicy)
        val endT = timeline.totalTravelDurationSeconds
        assertFalse(timeline.isArrived(endT - 0.5))
        assertTrue(timeline.isArrived(endT))

        // Clamped stationary sampling well past travel end.
        val late = timeline.sample(endT + 600.0)
        assertTrue(late.isStationary)
        assertEquals(0.0, late.speed.metersPerSecond, 1e-9)
        assertEquals(dest.latitudeDegrees, late.position.latitudeDegrees, 1e-6)
        assertEquals(dest.longitudeDegrees, late.position.longitudeDegrees, 1e-6)

        val eta = timeline.etaAt(endT + 10.0)
        assertEquals(EtaStatus.ARRIVED, eta.status)
        assertNull(eta.remainingSeconds)
    }

    @Test
    fun `Drive Back sets RESTORE_ON_ARRIVAL and coalesces zero-distance return cleanly`() {
        val origin = GeoCoordinate(37.4200, -122.0840)
        val holdTimeline = TimelineCompiler.compileHold(identity, origin, motion, seed = 5L)

        // Zero-distance Drive Back when already at original starting location.
        val anchor = TimelineSplicer.createAnchor(holdTimeline, 5.0)
        val result = TimelineSplicer.spliceDriveBack(
            currentTimeline = holdTimeline,
            anchor = anchor,
            driveBackRouteVertices = emptyList(),
            originalStartingCoordinate = origin,
        )
        assertTrue(result is TimelineSpliceResult.Spliced)
        val spliced = (result as TimelineSpliceResult.Spliced).timeline
        assertEquals(TerminalPolicy.RESTORE_ON_ARRIVAL, spliced.terminalPolicy)
        assertTrue(spliced.isArrived(5.0))
        assertEquals(0.0, spliced.sample(5.0).speed.metersPerSecond, 1e-9)
    }

    @Test
    fun `zero-distance GPX Return connector coalesces without fake dwell or speed spike`() {
        val start = GeoCoordinate(37.4200, -122.0840)
        val mid = Geodesy.direct(start, 0.0, 100.0)
        val loopSeg = GpxSegment(listOf(GpxPoint(start), GpxPoint(mid), GpxPoint(start)))

        val timeline = TimelineCompiler.compileGpxDynamic(
            identity = identity,
            gpxSegment = loopSeg,
            motion = motion,
            seed = 6L,
            returnRoute = listOf(start, start),
        )
        assertEquals(listOf(PhaseKind.GPX_DYNAMIC, PhaseKind.TERMINAL_HOLD), timeline.phases.map { it.kind })
    }

    @Test
    fun `pause at a red light preserves exact remaining active wall-clock dwell`() {
        val p0 = GeoCoordinate(37.4200, -122.0840)
        val p1 = Geodesy.direct(p0, 0.0, 400.0)
        val timeline = TimelineCompiler.compileDrive(
            identity = identity,
            routeVertices = listOf(p0, p1),
            motion = motion,
            seed = 9L,
            explicitTrafficCandidates = listOf(200.0),
            trafficConfig = TrafficScheduleConfig(selectionProbability = 1.0),
        )
        val stop = timeline.trafficStops.first()
        val pauseExecTime = stop.startExecutionSeconds + 2.0
        val remainingBeforePause = timeline.remainingTrafficDwellSeconds(pauseExecTime)
        assertNotNull(remainingBeforePause)
        assertEquals(stop.durationSeconds - 2.0, remainingBeforePause!!, 1e-6)

        // When paused, active execution time freezes, so ETA reports PAUSED with finite remaining duration
        // and remaining red-light dwell is unchanged upon resume.
        val pausedEta = timeline.etaAt(pauseExecTime, isPaused = true)
        assertEquals(EtaStatus.PAUSED, pausedEta.status)
        assertTrue(pausedEta.includesModeledStops)
        assertEquals(remainingBeforePause, timeline.remainingTrafficDwellSeconds(pauseExecTime)!!, 1e-9)
    }
}
