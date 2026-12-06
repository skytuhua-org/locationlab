package org.locationlab.androidemulator.simulation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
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
import kotlin.math.PI

class TimelineSplicerTest {
    private val identity = SessionIdentity("sess-splice", "epoch-1", 2L, 0L)
    private val motion = MotionConfiguration(MotionProfile.CAR)

    @Test
    fun `compiles To Start + GPX + Return into one continuous timeline with finite ETA`() {
        val start = GeoCoordinate(37.4200, -122.0840)
        val gpxStart = Geodesy.direct(start, 0.0, 120.0)
        val gpxEnd = Geodesy.direct(gpxStart, 0.0, 200.0)
        val gpxSeg = GpxSegment(
            listOf(
                GpxPoint(gpxStart),
                GpxPoint(Geodesy.direct(gpxStart, 0.0, 100.0)),
                GpxPoint(gpxEnd),
            ),
        )

        val timeline = TimelineCompiler.compileGpxDynamic(
            identity = identity,
            gpxSegment = gpxSeg,
            motion = motion,
            seed = 12L,
            toStartRoute = listOf(start, gpxStart),
            returnRoute = listOf(gpxEnd, start),
        )

        assertEquals(
            listOf(PhaseKind.TO_START_CONNECTOR, PhaseKind.GPX_DYNAMIC, PhaseKind.RETURN_CONNECTOR, PhaseKind.TERMINAL_HOLD),
            timeline.phases.map { it.kind },
        )
        assertEquals(TerminalPolicy.HOLD_AT_DESTINATION, timeline.terminalPolicy)
        val eta = timeline.etaAt(0.0)
        assertEquals(EtaStatus.TRAVELING, eta.status)
        assertNotNull(eta.remainingSeconds)
        assertTrue(eta.remainingSeconds!! > 0.0 && eta.remainingSeconds!!.isFinite())
    }

    @Test
    fun `splices Drive Back seamlessly, preserves sessionId & generation, bumps revision, and rejects stale anchors`() {
        val origin = GeoCoordinate(37.4200, -122.0840)
        val dest = Geodesy.direct(origin, 0.0, 400.0)
        val driveTimeline = TimelineCompiler.compileDrive(
            identity = identity,
            routeVertices = listOf(origin, dest),
            motion = motion,
            seed = 33L,
        )

        val spliceT = 10.0
        val anchor = TimelineSplicer.createAnchor(driveTimeline, spliceT)
        val returnRoute = listOf(anchor.position, origin)

        val splicedResult = TimelineSplicer.spliceDriveBack(
            currentTimeline = driveTimeline,
            anchor = anchor,
            driveBackRouteVertices = returnRoute,
            originalStartingCoordinate = origin,
        )
        assertTrue(splicedResult is TimelineSpliceResult.Spliced)
        val spliced = (splicedResult as TimelineSpliceResult.Spliced).timeline
        assertEquals(identity.sessionId, spliced.identity.sessionId)
        assertEquals(identity.generation, spliced.identity.generation)
        assertEquals(identity.timelineRevision + 1L, spliced.identity.timelineRevision)
        assertEquals(TerminalPolicy.RESTORE_ON_ARRIVAL, spliced.terminalPolicy)
        assertTrue(spliced.phases.any { it.kind == PhaseKind.DRIVE_BACK })

        // Reject stale identity (older generation or revision).
        val staleAnchor = anchor.copy(identity = identity.copy(generation = identity.generation - 1L))
        val rejected = TimelineSplicer.spliceDriveBack(
            currentTimeline = driveTimeline,
            anchor = staleAnchor,
            driveBackRouteVertices = returnRoute,
            originalStartingCoordinate = origin,
        )
        assertTrue(rejected is TimelineSpliceResult.Rejected)
        assertEquals(SpliceRejectionReason.STALE_IDENTITY, (rejected as TimelineSpliceResult.Rejected).reason)

        // Reject off-road snap > 5 m at destination.
        val farDestination = Geodesy.direct(origin, PI / 2.0, 25.0)
        val badSnap = TimelineSplicer.spliceDriveBack(
            currentTimeline = driveTimeline,
            anchor = anchor,
            driveBackRouteVertices = listOf(anchor.position, farDestination),
            originalStartingCoordinate = origin,
        )
        assertEquals(SpliceRejectionReason.ROUTE_DESTINATION_SNAP_EXCEEDED, (badSnap as TimelineSpliceResult.Rejected).reason)
    }

    @Test
    fun `rejects incompatible To Start connector gap exceeding 5 meters`() {
        val p0 = GeoCoordinate(37.4200, -122.0840)
        val p1 = Geodesy.direct(p0, 0.0, 100.0)
        val farGpxStart = Geodesy.direct(p1, PI / 2.0, 20.0) // 20m gap > 5m policy
        val seg = GpxSegment(listOf(GpxPoint(farGpxStart), GpxPoint(Geodesy.direct(farGpxStart, 0.0, 100.0))))

        assertThrows(TimelineCompileException::class.java) {
            TimelineCompiler.compileGpxDynamic(
                identity = identity,
                gpxSegment = seg,
                motion = motion,
                seed = 1L,
                toStartRoute = listOf(p0, p1),
            )
        }
    }
}
