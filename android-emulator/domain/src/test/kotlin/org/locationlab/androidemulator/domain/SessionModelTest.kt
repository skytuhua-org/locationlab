package org.locationlab.androidemulator.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SessionModelTest {
    @Test
    fun `session transitions match the frozen table exactly`() {
        val expected = mapOf(
            SessionState.DISCONNECTED to setOf(SessionState.DISCOVERING),
            SessionState.DISCOVERING to setOf(SessionState.READY, SessionState.DISCONNECTED),
            SessionState.READY to setOf(SessionState.PREPARING, SessionState.DISCONNECTED),
            SessionState.PREPARING to setOf(SessionState.RUNNING, SessionState.HOLDING, SessionState.READY, SessionState.RESTORE_REQUIRED),
            SessionState.RUNNING to setOf(
                SessionState.PAUSED,
                SessionState.HOLDING,
                SessionState.DRIVING_BACK,
                SessionState.RESTORING,
                SessionState.RECONNECTING,
                SessionState.RESTORE_REQUIRED,
            ),
            SessionState.PAUSED to setOf(
                SessionState.RUNNING,
                SessionState.DRIVING_BACK,
                SessionState.RESTORING,
                SessionState.RECONNECTING,
                SessionState.RESTORE_REQUIRED,
            ),
            SessionState.HOLDING to setOf(
                SessionState.DRIVING_BACK,
                SessionState.RESTORING,
                SessionState.RECONNECTING,
                SessionState.RESTORE_REQUIRED,
            ),
            SessionState.DRIVING_BACK to setOf(
                SessionState.RESTORING,
                SessionState.PAUSED,
                SessionState.RECONNECTING,
                SessionState.RESTORE_REQUIRED,
            ),
            SessionState.RECONNECTING to setOf(SessionState.RESTORE_REQUIRED, SessionState.DISCONNECTED),
            SessionState.RESTORE_REQUIRED to setOf(SessionState.RESTORING),
            SessionState.RESTORING to setOf(SessionState.RESTORED, SessionState.RESTORE_UNCONFIRMED),
            SessionState.RESTORED to setOf(SessionState.READY, SessionState.DISCONNECTED),
            SessionState.RESTORE_UNCONFIRMED to setOf(SessionState.RESTORING, SessionState.DISCONNECTED),
        )

        for (state in SessionState.entries) {
            for (next in SessionState.entries) {
                assertEquals(next in expected.getValue(state), state.canTransitionTo(next), "$state -> $next")
            }
        }
        assertTrue(SessionState.RECONNECTING.canTransitionTo(SessionState.RESTORE_REQUIRED))
        assertFalse(SessionState.RECONNECTING.canTransitionTo(SessionState.RUNNING))
        assertTrue(SessionState.RESTORE_REQUIRED.canTransitionTo(SessionState.RESTORING))
        assertTrue(SessionState.PREPARING.canTransitionTo(SessionState.READY))
    }

    @Test
    fun `session identity increments and compares generation and revision`() {
        val identity = SessionIdentity("session", "epoch", 2L, 4L)
        val sameSession = SessionIdentity("session", "epoch", 3L, 0L)

        assertEquals(identity.copy(generation = 3L), identity.nextGeneration())
        assertEquals(identity.copy(timelineRevision = 5L), identity.nextRevision())
        assertTrue(identity.isSameSession(sameSession))
        assertTrue(identity.isStaleComparedTo(sameSession))
        assertFalse(sameSession.isStaleComparedTo(identity))
        assertTrue(identity.isStaleComparedTo(SessionIdentity("other", "epoch", 0L, 0L)))
        assertTrue(identity.isStaleComparedTo(SessionIdentity("session", "new-epoch", 0L, 0L)))
        assertTrue(identity.isStaleComparedTo(identity.copy(timelineRevision = 5L)))
    }

    @Test
    fun `restore outcome maps complete progress and unresolved outcomes`() {
        val identity = SessionIdentity("session", "epoch", 0L, 0L)
        val complete = RestoreOutcome(identity, true, true, true, RestoreStageStatus.SUCCEEDED)
        val progressing = RestoreOutcome(identity, true, false, false, RestoreStageStatus.IN_PROGRESS)
        val unresolved = RestoreOutcome(identity, true, true, true, RestoreStageStatus.UNCONFIRMED)

        assertTrue(complete.isFullyRestored)
        assertEquals(SessionState.RESTORED, complete.resultingState)
        assertEquals(SessionState.RESTORING, progressing.resultingState)
        assertFalse(unresolved.isFullyRestored)
        assertEquals(SessionState.RESTORE_UNCONFIRMED, unresolved.resultingState)
        assertTrue(RestoreStageStatus.NOT_APPLICABLE.isSettledSuccess)
        assertFalse(RestoreStageStatus.UNCONFIRMED.isSettledSuccess)
    }

    @Test
    fun `starting baseline rejects origin island except developer established`() {
        val origin = GeoCoordinate(0.0, 0.0)

        assertThrows(IllegalArgumentException::class.java) {
            StartingBaseline(origin, source = BaselineSource.EMULATOR_READBACK, capturedAtHostNanos = 0L, restoreStrategyId = "restore")
        }
        assertEquals(
            BaselineSource.DEVELOPER_ESTABLISHED,
            StartingBaseline(origin, source = BaselineSource.DEVELOPER_ESTABLISHED, capturedAtHostNanos = 0L, restoreStrategyId = "restore").source,
        )
    }

    @Test
    fun `sensor capability requires every raw channel qualified over supported transport`() {
        val complete = SensorChannel.REQUIRED_RAW.map {
            ChannelCapability(it, TransportMode.GRPC_CONTROLLER, writable = true, readable = true)
        }
        val qualified = capabilities(complete, releaseQualified = true)

        assertTrue(qualified.supportsFullSyntheticSensors)
        assertNull(qualified.capabilityFor(SensorChannel.GPS))
        assertFalse(capabilities(complete.filterNot { it.channel == SensorChannel.GYROSCOPE }, true).supportsFullSyntheticSensors)
        assertFalse(capabilities(complete, true, TransportMode.ADB_CONSOLE_DEGRADED).supportsFullSyntheticSensors)
        assertFalse(capabilities(complete, true, TransportMode.UNAVAILABLE).supportsFullSyntheticSensors)
        assertFalse(capabilities(complete, false).supportsFullSyntheticSensors)
        assertTrue(
            capabilities(
                complete + ChannelCapability(SensorChannel.GPS, TransportMode.GRPC_CONTROLLER, true, false),
                true,
            ).supportsLocation,
        )
    }

    @Test
    fun `traffic stop duration accepts endpoints and rejects values outside them`() {
        assertEquals(5, trafficStop(5).durationSeconds)
        assertEquals(40, trafficStop(40).durationSeconds)
        assertThrows(IllegalArgumentException::class.java) { trafficStop(4) }
        assertThrows(IllegalArgumentException::class.java) { trafficStop(41) }
    }

    @Test
    fun `GPX library validates its digest`() {
        assertEquals("a".repeat(64), gpxItem().contentSha256)
        assertThrows(IllegalArgumentException::class.java) { gpxItem(contentSha256 = "A".repeat(64)) }
        assertThrows(IllegalArgumentException::class.java) { gpxItem(contentSha256 = "a".repeat(63)) }
    }

    @Test
    fun `ETA validates nullability by status`() {
        assertEquals(120.0, EtaEstimate(EtaStatus.TRAVELING, 120.0).remainingSeconds)
        assertEquals(null, EtaEstimate(EtaStatus.ARRIVED, null).remainingSeconds)
        assertThrows(IllegalArgumentException::class.java) { EtaEstimate(EtaStatus.TRAVELING, null) }
        assertThrows(IllegalArgumentException::class.java) { EtaEstimate(EtaStatus.ARRIVED, 0.0) }
    }

    @Test
    fun `active snapshot requires identity`() {
        assertThrows(IllegalArgumentException::class.java) {
            SessionSnapshot(SessionState.RUNNING, capturedAtHostNanos = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SessionSnapshot(SessionState.RESTORING, capturedAtHostNanos = 0L)
        }
        assertEquals(SessionState.READY, SessionSnapshot(SessionState.READY, capturedAtHostNanos = 0L).state)
    }

    private fun capabilities(
        channels: List<ChannelCapability>,
        releaseQualified: Boolean,
        transport: TransportMode = TransportMode.GRPC_CONTROLLER,
    ) = EmulatorCapabilities(
        emulatorVersion = "1",
        systemImageFingerprint = "fingerprint",
        descriptorSha256 = emptyMap(),
        primaryTransport = transport,
        channels = channels,
        sensorOverrideReleaseQualified = releaseQualified,
        probedAtHostNanos = 0L,
    )

    private fun trafficStop(durationSeconds: Int) = TrafficStopEvent("stop", 0, 100.0, 0.0, durationSeconds)

    private fun gpxItem(contentSha256: String = "a".repeat(64)) = GpxLibraryItem(
        libraryId = "library",
        displayName = "Track",
        contentSha256 = contentSha256,
        sizeBytes = 1L,
        importedAtEpochMillis = 0L,
        schemaVersion = 1,
        trackCount = 0,
        segmentCount = 0,
        pointCount = 0,
        hasCompleteTimestamps = false,
        recordedDurationSeconds = null,
    )
}
