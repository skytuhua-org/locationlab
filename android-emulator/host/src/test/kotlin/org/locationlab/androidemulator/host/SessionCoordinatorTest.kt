package org.locationlab.androidemulator.host

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.locationlab.androidemulator.bridge.EmulatorIdentity
import org.locationlab.androidemulator.bridge.EmulatorTransport
import org.locationlab.androidemulator.bridge.PhysicalModelParameter
import org.locationlab.androidemulator.bridge.PhysicalModelRestoreStrategy
import org.locationlab.androidemulator.bridge.PhysicalModelStatus
import org.locationlab.androidemulator.bridge.PhysicalModelTarget
import org.locationlab.androidemulator.domain.BaselineSource
import org.locationlab.androidemulator.domain.ChannelCapability
import org.locationlab.androidemulator.domain.ChannelReadback
import org.locationlab.androidemulator.domain.ChannelReceipt
import org.locationlab.androidemulator.domain.DeviceMount
import org.locationlab.androidemulator.domain.EmulatorCapabilities
import org.locationlab.androidemulator.domain.FrameIdentity
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.GpxTimingMode
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.ReadbackAvailability
import org.locationlab.androidemulator.domain.SensorChannel
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.SessionState
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.StartingBaseline
import org.locationlab.androidemulator.domain.SubmissionOutcome
import org.locationlab.androidemulator.domain.TransportMode
import org.locationlab.androidemulator.domain.Vec3
import org.locationlab.androidemulator.protocol.CommandEnvelope
import org.locationlab.androidemulator.protocol.DeleteGpx
import org.locationlab.androidemulator.protocol.DriveBack
import org.locationlab.androidemulator.protocol.ImportGpx
import org.locationlab.androidemulator.protocol.Pause
import org.locationlab.androidemulator.protocol.RestoreLocation
import org.locationlab.androidemulator.protocol.ResultStatus
import org.locationlab.androidemulator.protocol.Resume
import org.locationlab.androidemulator.protocol.SetMotionProfile
import org.locationlab.androidemulator.protocol.SetPlaybackRate
import org.locationlab.androidemulator.protocol.StartDrive
import org.locationlab.androidemulator.protocol.StartGpx
import org.locationlab.androidemulator.protocol.StartHold
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.Base64

class SessionCoordinatorTest {

    private val emulator = EmulatorIdentity("Pixel_9_API_35", "emulator-5554", 500L, 1_000L, emulatorVersion = "37.3.10")

    private class InMemoryTransport : EmulatorTransport {
        var lat: Double = 37.422
        var lon: Double = -122.084
        var alt: Double = 10.0

        override suspend fun probe(identity: EmulatorIdentity): EmulatorCapabilities = EmulatorCapabilities(
            emulatorVersion = "37.3.10",
            systemImageFingerprint = "fp",
            descriptorSha256 = emptyMap(),
            primaryTransport = TransportMode.GRPC_CONTROLLER,
            channels = listOf(
                ChannelCapability(SensorChannel.GPS, TransportMode.GRPC_CONTROLLER, true, true, 1.0),
                ChannelCapability(SensorChannel.ACCELEROMETER, TransportMode.GRPC_CONTROLLER, true, true, 50.0),
                ChannelCapability(SensorChannel.GYROSCOPE, TransportMode.GRPC_CONTROLLER, true, true, 50.0),
                ChannelCapability(SensorChannel.MAGNETOMETER, TransportMode.GRPC_CONTROLLER, true, true, 50.0),
            ),
            sensorOverrideReleaseQualified = true,
            probedAtHostNanos = 1L,
        )

        override suspend fun applyGps(frame: FrameIdentity, fix: GpsFix, deadlineMs: Long): ChannelReceipt {
            lat = fix.coordinate.latitudeDegrees
            lon = fix.coordinate.longitudeDegrees
            alt = fix.coordinate.altitudeMeters ?: 0.0
            return ChannelReceipt(SensorChannel.GPS, frame, SubmissionOutcome.ACCEPTED, 1L, 2L)
        }

        override suspend fun applySensors(frame: FrameIdentity, sensors: RawSensorFrame, deadlineMs: Long): List<ChannelReceipt> =
            SensorChannel.REQUIRED_RAW.map { ChannelReceipt(it, frame, SubmissionOutcome.ACCEPTED, 1L, 2L) }

        override suspend fun readBack(channels: Set<SensorChannel>, deadlineMs: Long): List<ChannelReadback> =
            channels.map { ch ->
                when (ch) {
                    SensorChannel.GPS -> ChannelReadback(ch, listOf(lat, lon, alt, 0.0, 0.0), 10L, ReadbackAvailability.AVAILABLE)
                    SensorChannel.ACCELEROMETER -> ChannelReadback(ch, listOf(0.0, 0.0, 9.80665), 10L, ReadbackAvailability.AVAILABLE)
                    SensorChannel.GYROSCOPE -> ChannelReadback(ch, listOf(0.0, 0.0, 0.0), 10L, ReadbackAvailability.AVAILABLE)
                    SensorChannel.MAGNETOMETER -> ChannelReadback(ch, listOf(0.0, 25.0, -43.3), 10L, ReadbackAvailability.AVAILABLE)
                    else -> ChannelReadback(ch, emptyList(), 10L, ReadbackAvailability.UNSUPPORTED)
                }
            }

        override suspend fun getPhysicalModel(target: PhysicalModelTarget, deadlineMs: Long): PhysicalModelParameter =
            PhysicalModelParameter(target, listOf(0.0, 0.0, 0.0), PhysicalModelStatus.OK)

        override suspend fun setPhysicalModel(parameter: PhysicalModelParameter, deadlineMs: Long): PhysicalModelStatus =
            PhysicalModelStatus.OK

        override fun close() = Unit
    }

    @Test
    fun `executes full drive lifecycle, frame-boundary profile switch, pause resume, drive back, and auto-restore`(@TempDir tempDir: Path) = runTest {
        val transport = InMemoryTransport()
        val journal = RecoveryJournal(tempDir.resolve("journal.json"))
        val gpxRepo = GpxLibraryRepository(tempDir.resolve("gpx"))
        val strategy = PhysicalModelRestoreStrategy(barrierDelayMs = 0L)
        val restoreCoord = RestoreCoordinator(transport, journal, strategy)

        val coordinator = SessionCoordinator(
            scope = this,
            transport = transport,
            journal = journal,
            gpxRepository = gpxRepo,
            restoreStrategy = strategy,
            restoreCoordinator = restoreCoord,
        )

        assertEquals(SessionState.DISCONNECTED, coordinator.currentState())
        coordinator.connect(emulator)
        assertEquals(SessionState.READY, coordinator.currentState())

        // Start Drive
        val driveRes = coordinator.handleCommand(
            CommandEnvelope(
                requestId = "req-1",
                command = StartDrive(
                    destination = GeoCoordinate(37.423, -122.084),
                    motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT),
                    maxSpeed = Speed.fromKilometersPerHour(58.0),
                    seed = 42L,
                ),
            ),
        )
        assertEquals(ResultStatus.OK, driveRes.status)
        assertEquals(SessionState.RUNNING, coordinator.currentState())

        // Switch MotionProfile at frame boundary
        val switchRes = coordinator.handleCommand(
            CommandEnvelope(
                requestId = "req-2",
                command = SetMotionProfile(MotionProfile.BIKE, DeviceMount.HANDLEBAR),
            ),
        )
        assertEquals(ResultStatus.OK, switchRes.status)
        // Before stepping a frame, profile is still CAR
        assertEquals(MotionProfile.CAR, coordinator.currentSnapshot().motion?.profile)
        // After stepping one frame, profile switches cleanly at boundary and revision bumps
        coordinator.stepSimulationFrame(1.0)
        assertEquals(MotionProfile.BIKE, coordinator.currentSnapshot().motion?.profile)
        assertEquals(2L, coordinator.currentSnapshot().identity?.timelineRevision)

        // Pause & Resume & Rate change
        assertEquals(ResultStatus.OK, coordinator.handleCommand(CommandEnvelope(requestId = "req-3", command = Pause)).status)
        assertEquals(SessionState.PAUSED, coordinator.currentState())
        assertEquals(ResultStatus.OK, coordinator.handleCommand(CommandEnvelope(requestId = "req-4", command = Resume)).status)
        assertEquals(SessionState.RUNNING, coordinator.currentState())
        assertEquals(
            ResultStatus.OK,
            coordinator.handleCommand(CommandEnvelope(requestId = "req-5", command = SetPlaybackRate(PlaybackRate.of(2.0)))).status,
        )

        // Drive Back -> arrives and automatically restores
        assertEquals(ResultStatus.OK, coordinator.handleCommand(CommandEnvelope(requestId = "req-6", command = DriveBack)).status)
        assertEquals(SessionState.DRIVING_BACK, coordinator.currentState())
        coordinator.stepSimulationFrame(100.0) // Reach baseline destination
        assertEquals(SessionState.RESTORED, coordinator.currentState())
        assertEquals(false, journal.hasUnresolvedRestore())

        gpxRepo.close()
    }

    @Test
    fun `unresolved recovery journal blocks new sessions until RestoreLocation succeeds`(@TempDir tempDir: Path) = runTest {
        val transport = InMemoryTransport()
        val journal = RecoveryJournal(tempDir.resolve("journal.json"))
        val gpxRepo = GpxLibraryRepository(tempDir.resolve("gpx"))
        val strategy = PhysicalModelRestoreStrategy(barrierDelayMs = 0L)
        val restoreCoord = RestoreCoordinator(transport, journal, strategy)

        // Pre-seed unresolved journal simulating previous host crash
        val baseline = StartingBaseline(
            coordinate = GeoCoordinate(37.422, -122.084, 10.0),
            rawSensors = RawSensorFrame(Vec3(0.0, 0.0, 9.80665), Vec3.ZERO, Vec3(0.0, 25.0, -43.3)),
            source = BaselineSource.EMULATOR_READBACK,
            capturedAtHostNanos = 10L,
            restoreStrategyId = PhysicalModelRestoreStrategy.STRATEGY_ID,
        )
        journal.beginSession(SessionIdentity("crashed", emulator.emulatorEpoch, 1L, 1L), emulator, baseline, null, true)

        val coordinator = SessionCoordinator(
            scope = this,
            transport = transport,
            journal = journal,
            gpxRepository = gpxRepo,
            restoreStrategy = strategy,
            restoreCoordinator = restoreCoord,
        )

        coordinator.connect(emulator)
        assertEquals(SessionState.RESTORE_REQUIRED, coordinator.currentState())

        // Attempting StartHold must be rejected with RESTORE_UNRESOLVED
        val blocked = coordinator.handleCommand(
            CommandEnvelope(
                requestId = "req-hold",
                command = StartHold(
                    target = GeoCoordinate(37.425, -122.085),
                    motion = MotionConfiguration(MotionProfile.STATIONARY),
                    seed = 1L,
                ),
            ),
        )
        assertEquals(ResultStatus.RESTORE_UNRESOLVED, blocked.status)

        // Running RestoreLocation clears unresolved state and allows new sessions
        val restoreRes = coordinator.handleCommand(CommandEnvelope(requestId = "req-restore", command = RestoreLocation))
        assertEquals(ResultStatus.OK, restoreRes.status)
        assertEquals(SessionState.RESTORED, coordinator.currentState())

        val holdAfterRestore = coordinator.handleCommand(
            CommandEnvelope(
                requestId = "req-hold-2",
                command = StartHold(
                    target = GeoCoordinate(37.425, -122.085),
                    motion = MotionConfiguration(MotionProfile.STATIONARY),
                    seed = 1L,
                ),
            ),
        )
        assertEquals(ResultStatus.OK, holdAfterRestore.status)
        assertEquals(SessionState.HOLDING, coordinator.currentState())

        gpxRepo.close()
    }

    @Test
    fun `protects active GPX item from deletion and detects emulator restart`(@TempDir tempDir: Path) = runTest {
        val transport = InMemoryTransport()
        val journal = RecoveryJournal(tempDir.resolve("journal.json"))
        val gpxRepo = GpxLibraryRepository(tempDir.resolve("gpx"))
        val strategy = PhysicalModelRestoreStrategy(barrierDelayMs = 0L)
        val coordinator = SessionCoordinator(
            scope = this,
            transport = transport,
            journal = journal,
            gpxRepository = gpxRepo,
            restoreStrategy = strategy,
            restoreCoordinator = RestoreCoordinator(transport, journal, strategy),
        )
        coordinator.connect(emulator)

        val sampleGpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="LocationLab">
              <trk><trkseg>
                <trkpt lat="37.422" lon="-122.084"><time>2026-12-05T00:00:00Z</time></trkpt>
                <trkpt lat="37.423" lon="-122.084"><time>2026-12-05T00:00:10Z</time></trkpt>
              </trkseg></trk>
            </gpx>
        """.trimIndent()
        val b64 = Base64.getEncoder().encodeToString(sampleGpx.toByteArray(StandardCharsets.UTF_8))

        val imp = coordinator.handleCommand(CommandEnvelope(requestId = "imp-1", command = ImportGpx("sample.gpx", b64)))
        assertEquals(ResultStatus.OK, imp.status)
        val itemId = (imp.payload as org.locationlab.androidemulator.protocol.GpxImported).item.libraryId

        val startGpx = coordinator.handleCommand(
            CommandEnvelope(
                requestId = "gpx-1",
                command = StartGpx(
                    libraryId = itemId,
                    timing = GpxTimingMode.RECORDED,
                    motion = MotionConfiguration(MotionProfile.CAR),
                    maxSpeed = Speed.fromKilometersPerHour(58.0),
                    seed = 7L,
                ),
            ),
        )
        assertEquals(ResultStatus.OK, startGpx.status)

        // Delete while active must fail with BUSY
        val delRes = coordinator.handleCommand(CommandEnvelope(requestId = "del-1", command = DeleteGpx(itemId)))
        assertEquals(ResultStatus.BUSY, delRes.status)
        assertEquals("GPX_IN_USE", delRes.errorCode)

        // Emulator restart invalidates active session and enters RESTORE_REQUIRED
        val restarted = emulator.copy(bootEpochMillis = emulator.bootEpochMillis + 50_000L)
        coordinator.onEmulatorRestartDetected(restarted)
        assertEquals(SessionState.RESTORE_REQUIRED, coordinator.currentState())

        // Stale generation command is rejected
        val staleRes = coordinator.handleCommand(
            CommandEnvelope(requestId = "stale-1", sessionGeneration = 999L, command = Pause),
        )
        assertEquals(ResultStatus.STALE_GENERATION, staleRes.status)
        assertTrue(gpxRepo.getItem(itemId) != null)

        gpxRepo.close()
    }

    @Test
    fun `gates GPS to 1 Hz while emitting IMU every 50 Hz tick and immediately on frame 0 and state transitions`(@TempDir tempDir: Path) = runTest {
        val gpsSeqs = java.util.concurrent.CopyOnWriteArrayList<Long>()
        val imuSeqs = java.util.concurrent.CopyOnWriteArrayList<Long>()

        val transport = object : EmulatorTransport {
            private val delegate = InMemoryTransport()
            override suspend fun probe(identity: EmulatorIdentity): EmulatorCapabilities = delegate.probe(identity)
            override suspend fun applyGps(frame: FrameIdentity, fix: GpsFix, deadlineMs: Long): ChannelReceipt {
                gpsSeqs += frame.sequence
                return delegate.applyGps(frame, fix, deadlineMs)
            }
            override suspend fun applySensors(frame: FrameIdentity, sensors: RawSensorFrame, deadlineMs: Long): List<ChannelReceipt> {
                imuSeqs += frame.sequence
                return delegate.applySensors(frame, sensors, deadlineMs)
            }
            override suspend fun readBack(channels: Set<SensorChannel>, deadlineMs: Long): List<ChannelReadback> =
                delegate.readBack(channels, deadlineMs)
            override suspend fun getPhysicalModel(target: PhysicalModelTarget, deadlineMs: Long): PhysicalModelParameter =
                delegate.getPhysicalModel(target, deadlineMs)
            override suspend fun setPhysicalModel(parameter: PhysicalModelParameter, deadlineMs: Long): PhysicalModelStatus =
                delegate.setPhysicalModel(parameter, deadlineMs)
            override fun close() = delegate.close()
        }

        val journal = RecoveryJournal(tempDir.resolve("journal.json"))
        val gpxRepo = GpxLibraryRepository(tempDir.resolve("gpx"))
        val strategy = PhysicalModelRestoreStrategy(barrierDelayMs = 0L)
        val coordinator = SessionCoordinator(
            scope = this,
            transport = transport,
            journal = journal,
            gpxRepository = gpxRepo,
            restoreStrategy = strategy,
            restoreCoordinator = RestoreCoordinator(transport, journal, strategy),
        )
        coordinator.connect(emulator)

        val driveRes = coordinator.handleCommand(
            CommandEnvelope(
                requestId = "req-50hz-drive",
                command = StartDrive(
                    destination = GeoCoordinate(37.450, -122.084),
                    motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT),
                    maxSpeed = Speed.fromKilometersPerHour(58.0),
                    seed = 99L,
                ),
            ),
        )
        assertEquals(ResultStatus.OK, driveRes.status)

        // Frame 0 + 100 ticks at 50 Hz (20 ms each) = 2.0 seconds
        coordinator.stepSimulationFrame(0.0)
        testScheduler.advanceUntilIdle()
        repeat(100) {
            coordinator.stepSimulationFrame(0.02)
            testScheduler.advanceUntilIdle()
        }

        // Every tick emits IMU; GPS emits on frame 0, frame 50 (1.0 s), and frame 100 (2.0 s).
        assertEquals(101, imuSeqs.size)
        assertEquals(listOf(0L, 50L, 100L), gpsSeqs.toList())

        // State transition (DriveBack) must emit GPS immediately on the next 20 ms tick
        val driveBackRes = coordinator.handleCommand(CommandEnvelope(requestId = "req-50hz-db", command = DriveBack))
        assertEquals(ResultStatus.OK, driveBackRes.status)
        coordinator.stepSimulationFrame(0.02)
        testScheduler.advanceUntilIdle()

        assertEquals(102, imuSeqs.size)
        assertEquals(listOf(0L, 50L, 100L, 101L), gpsSeqs.toList())

        gpxRepo.close()
    }

    @Test
    fun `updates activeMotion when SetMotionProfile is called before starting a session`(@TempDir tempDir: Path) = runTest {
        val transport = InMemoryTransport()
        val journal = RecoveryJournal(tempDir.resolve("journal.json"))
        val gpxRepo = GpxLibraryRepository(tempDir.resolve("gpx"))
        val strategy = PhysicalModelRestoreStrategy(barrierDelayMs = 0L)
        val coordinator = SessionCoordinator(
            scope = this,
            transport = transport,
            journal = journal,
            gpxRepository = gpxRepo,
            restoreStrategy = strategy,
            restoreCoordinator = RestoreCoordinator(transport, journal, strategy),
        )
        coordinator.connect(emulator)

        val preStart = coordinator.handleCommand(
            CommandEnvelope(
                requestId = "req-pre-profile",
                command = SetMotionProfile(MotionProfile.WALKING, DeviceMount.HANDHELD),
            ),
        )
        assertEquals(ResultStatus.OK, preStart.status)
        assertEquals(MotionProfile.WALKING, coordinator.currentSnapshot().motion?.profile)
        assertEquals(DeviceMount.HANDHELD, coordinator.currentSnapshot().motion?.mount)

        gpxRepo.close()
    }
}
