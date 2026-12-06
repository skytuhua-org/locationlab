package org.locationlab.androidemulator.host

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.locationlab.androidemulator.bridge.CapturedPhysicalModel
import org.locationlab.androidemulator.bridge.EmulatorIdentity
import org.locationlab.androidemulator.bridge.EmulatorTransport
import org.locationlab.androidemulator.bridge.PhysicalModelParameter
import org.locationlab.androidemulator.bridge.PhysicalModelRestoreStrategy
import org.locationlab.androidemulator.bridge.PhysicalModelStatus
import org.locationlab.androidemulator.bridge.PhysicalModelTarget
import org.locationlab.androidemulator.domain.BaselineSource
import org.locationlab.androidemulator.domain.ChannelReadback
import org.locationlab.androidemulator.domain.ChannelReceipt
import org.locationlab.androidemulator.domain.EmulatorCapabilities
import org.locationlab.androidemulator.domain.FrameIdentity
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.ReadbackAvailability
import org.locationlab.androidemulator.domain.SensorChannel
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.SessionState
import org.locationlab.androidemulator.domain.StartingBaseline
import org.locationlab.androidemulator.domain.SubmissionOutcome
import org.locationlab.androidemulator.domain.TransportMode
import org.locationlab.androidemulator.domain.Vec3
import java.nio.file.Path

class RestoreCoordinatorFaultTest {

    private val emulator = EmulatorIdentity("Pixel_9", "emulator-5554", 100L, 1_000L)
    private val baseline = StartingBaseline(
        coordinate = GeoCoordinate(37.422, -122.084, 10.0),
        rawSensors = RawSensorFrame(Vec3(0.0, 0.0, 9.80665), Vec3.ZERO, Vec3(0.0, 25.0, -43.3)),
        source = BaselineSource.EMULATOR_READBACK,
        capturedAtHostNanos = 1_000L,
        restoreStrategyId = PhysicalModelRestoreStrategy.STRATEGY_ID,
    )

    private class FakeTransport(
        var gpsReadbackLat: Double = 37.422,
        var gpsReadbackLon: Double = -122.084,
        var failPhysicalModelSet: Boolean = false,
        var failGyroWrite: Boolean = false,
    ) : EmulatorTransport {
        override suspend fun probe(identity: EmulatorIdentity): EmulatorCapabilities = EmulatorCapabilities(
            emulatorVersion = "37.3.10",
            systemImageFingerprint = "fp",
            descriptorSha256 = emptyMap(),
            primaryTransport = TransportMode.GRPC_CONTROLLER,
            channels = emptyList(),
            sensorOverrideReleaseQualified = true,
            probedAtHostNanos = 1L,
        )

        override suspend fun applyGps(frame: FrameIdentity, fix: GpsFix, deadlineMs: Long): ChannelReceipt =
            ChannelReceipt(SensorChannel.GPS, frame, SubmissionOutcome.ACCEPTED, 1L, 2L)

        override suspend fun applySensors(frame: FrameIdentity, sensors: RawSensorFrame, deadlineMs: Long): List<ChannelReceipt> =
            listOf(
                ChannelReceipt(SensorChannel.ACCELEROMETER, frame, SubmissionOutcome.ACCEPTED, 1L, 2L),
                ChannelReceipt(
                    SensorChannel.GYROSCOPE,
                    frame,
                    if (failGyroWrite) SubmissionOutcome.REJECTED else SubmissionOutcome.ACCEPTED,
                    1L,
                    2L,
                ),
                ChannelReceipt(SensorChannel.MAGNETOMETER, frame, SubmissionOutcome.ACCEPTED, 1L, 2L),
            )

        override suspend fun readBack(channels: Set<SensorChannel>, deadlineMs: Long): List<ChannelReadback> =
            channels.map { ch ->
                when (ch) {
                    SensorChannel.GPS -> ChannelReadback(
                        SensorChannel.GPS,
                        listOf(gpsReadbackLat, gpsReadbackLon, 10.0, 0.0, 0.0),
                        10L,
                        ReadbackAvailability.AVAILABLE,
                    )
                    SensorChannel.ACCELEROMETER -> ChannelReadback(
                        SensorChannel.ACCELEROMETER,
                        listOf(0.0, 0.0, 9.80665),
                        10L,
                        ReadbackAvailability.AVAILABLE,
                    )
                    SensorChannel.GYROSCOPE -> ChannelReadback(
                        SensorChannel.GYROSCOPE,
                        listOf(0.0, 0.0, 0.0),
                        10L,
                        ReadbackAvailability.AVAILABLE,
                    )
                    SensorChannel.MAGNETOMETER -> ChannelReadback(
                        SensorChannel.MAGNETOMETER,
                        listOf(0.0, 25.0, -43.3),
                        10L,
                        ReadbackAvailability.AVAILABLE,
                    )
                    else -> ChannelReadback(ch, emptyList(), 10L, ReadbackAvailability.UNSUPPORTED)
                }
            }

        override suspend fun getPhysicalModel(target: PhysicalModelTarget, deadlineMs: Long): PhysicalModelParameter =
            PhysicalModelParameter(target, listOf(0.0, 0.0, 0.0), PhysicalModelStatus.OK)

        override suspend fun setPhysicalModel(parameter: PhysicalModelParameter, deadlineMs: Long): PhysicalModelStatus =
            if (failPhysicalModelSet) PhysicalModelStatus.NO_SERVICE else PhysicalModelStatus.OK

        override fun close() = Unit
    }

    @Test
    fun `successful restore increments generation, verifies stability, and clears unresolved journal`(@TempDir tempDir: Path) = runTest {
        val journal = RecoveryJournal(tempDir.resolve("journal.json"))
        val sessionId = SessionIdentity("s1", emulator.emulatorEpoch, 1L, 1L)
        journal.beginSession(sessionId, emulator, baseline, CapturedPhysicalModel(), sensorsWereActive = true)
        assertTrue(journal.hasUnresolvedRestore())

        var bumpedGen = 0L
        val coordinator = RestoreCoordinator(
            transport = FakeTransport(),
            journal = journal,
            restoreStrategy = PhysicalModelRestoreStrategy(barrierDelayMs = 0L),
        )

        val outcome = coordinator.executeRestore(
            currentIdentity = sessionId,
            baseline = baseline,
            physicalModel = CapturedPhysicalModel(position = listOf(0.0, 0.0, 0.0), rotation = listOf(0.0, 0.0, 0.0)),
            sensorsWereActive = true,
            onGenerationIncremented = { bumpedGen = it.generation },
        )

        assertEquals(2L, bumpedGen)
        assertTrue(outcome.isFullyRestored)
        assertEquals(SessionState.RESTORED, outcome.resultingState)
        assertFalse(journal.hasUnresolvedRestore())
    }

    @Test
    fun `partial sensor failure or physical-model release failure retains RESTORE_UNCONFIRMED`(@TempDir tempDir: Path) = runTest {
        val journal = RecoveryJournal(tempDir.resolve("journal.json"))
        val sessionId = SessionIdentity("s1", emulator.emulatorEpoch, 1L, 1L)
        journal.beginSession(sessionId, emulator, baseline, null, sensorsWereActive = true)

        val coordinator = RestoreCoordinator(
            transport = FakeTransport(failPhysicalModelSet = true, failGyroWrite = true),
            journal = journal,
            restoreStrategy = PhysicalModelRestoreStrategy(barrierDelayMs = 0L),
        )

        val outcome = coordinator.executeRestore(
            currentIdentity = sessionId,
            baseline = baseline,
            sensorsWereActive = true,
        )

        assertFalse(outcome.isFullyRestored)
        assertFalse(outcome.overrideReleaseVerified)
        assertFalse(outcome.sensorValuesRestored)
        assertEquals(SessionState.RESTORE_UNCONFIRMED, outcome.resultingState)
        assertTrue(journal.hasUnresolvedRestore())
    }

    @Test
    fun `unstable GPS readback mismatch retains RESTORE_UNCONFIRMED`(@TempDir tempDir: Path) = runTest {
        val journal = RecoveryJournal(tempDir.resolve("journal.json"))
        val sessionId = SessionIdentity("s1", emulator.emulatorEpoch, 1L, 1L)
        journal.beginSession(sessionId, emulator, baseline, null, sensorsWereActive = false)

        val coordinator = RestoreCoordinator(
            transport = FakeTransport(gpsReadbackLat = 40.0, gpsReadbackLon = -74.0), // Does not match baseline 37.422
            journal = journal,
            restoreStrategy = PhysicalModelRestoreStrategy(barrierDelayMs = 0L),
        )

        val outcome = coordinator.executeRestore(
            currentIdentity = sessionId,
            baseline = baseline,
            sensorsWereActive = false,
        )

        assertFalse(outcome.locationRestored)
        assertEquals(SessionState.RESTORE_UNCONFIRMED, outcome.resultingState)
        assertTrue(journal.hasUnresolvedRestore())
    }
}
