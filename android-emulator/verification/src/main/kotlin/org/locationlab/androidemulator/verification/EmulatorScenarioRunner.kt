package org.locationlab.androidemulator.verification

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import org.locationlab.androidemulator.bridge.EmulatorIdentity
import org.locationlab.androidemulator.bridge.EmulatorTransport
import org.locationlab.androidemulator.bridge.PhysicalModelParameter
import org.locationlab.androidemulator.bridge.PhysicalModelRestoreStrategy
import org.locationlab.androidemulator.bridge.PhysicalModelStatus
import org.locationlab.androidemulator.bridge.PhysicalModelTarget
import org.locationlab.androidemulator.domain.ChannelCapability
import org.locationlab.androidemulator.domain.ChannelReadback
import org.locationlab.androidemulator.domain.ChannelReceipt
import org.locationlab.androidemulator.domain.EmulatorCapabilities
import org.locationlab.androidemulator.domain.FrameIdentity
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.ReadbackAvailability
import org.locationlab.androidemulator.domain.SensorChannel
import org.locationlab.androidemulator.domain.SessionSnapshot
import org.locationlab.androidemulator.domain.SubmissionOutcome
import org.locationlab.androidemulator.domain.TransportMode
import org.locationlab.androidemulator.host.GpxLibraryRepository
import org.locationlab.androidemulator.host.HostClock
import org.locationlab.androidemulator.host.RecoveryJournal
import org.locationlab.androidemulator.host.RestoreCoordinator
import org.locationlab.androidemulator.host.RoutingHostGateway
import org.locationlab.androidemulator.host.SessionCoordinator
import org.locationlab.androidemulator.host.SimulationCoreTimelineCompiler
import org.locationlab.androidemulator.routing.OfflineFixtureRoutingProvider
import org.locationlab.androidemulator.routing.RoutingProvider
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Deterministic virtual clock for scenario verification without wall-clock flakiness.
 */
class DeterministicVerificationClock(initialNanos: Long = 1_000_000_000L) : HostClock {
    private val currentNanos = AtomicLong(initialNanos)
    override fun nanoTime(): Long = currentNanos.get()
    override fun currentTimeMillis(): Long = currentNanos.get() / 1_000_000L
    override suspend fun delayNanos(nanos: Long) {
        advanceNanos(nanos)
    }
    fun advanceNanos(deltaNanos: Long): Long = currentNanos.addAndGet(deltaNanos.coerceAtLeast(0L))
    fun advanceMillis(deltaMs: Long): Long = advanceNanos(deltaMs * 1_000_000L)
}

/**
 * Realistic in-memory [EmulatorTransport] for end-to-end verification against [SessionCoordinator].
 * Records every submitted GPS fix, raw sensor frame, physical model mutation, and supports:
 * - full gRPC capability mode OR ADB GPS-only fallback mode
 * - configurable RPC write delay (for delayed-write / restore fencing tests)
 * - simulated emulator restart (epoch bump)
 */
class SimulatedEmulatorTransport(
    initialLat: Double = 37.4220,
    initialLon: Double = -122.0840,
    initialAlt: Double = 10.0,
    private val clock: HostClock = HostClock.SYSTEM,
    var primaryTransport: TransportMode = TransportMode.GRPC_CONTROLLER,
    var sensorsQualified: Boolean = true,
    var writeDelayMs: Long = 0L,
    var failRestorePhysicalModel: Boolean = false,
) : EmulatorTransport {
    @Volatile
    var lat: Double = initialLat

    @Volatile
    var lon: Double = initialLon

    @Volatile
    var alt: Double = initialAlt

    @Volatile
    var lastRawSensors: RawSensorFrame = RawSensorFrame(
        accelerometerMps2 = org.locationlab.androidemulator.domain.Vec3(0.0, 0.0, 9.80665),
        gyroscopeRadPerSec = org.locationlab.androidemulator.domain.Vec3.ZERO,
        magneticFieldMicrotesla = org.locationlab.androidemulator.domain.Vec3(0.0, 25.0, -43.3),
    )

    val submittedGps: CopyOnWriteArrayList<Pair<FrameIdentity, GpsFix>> = CopyOnWriteArrayList()
    val submittedSensors: CopyOnWriteArrayList<Pair<FrameIdentity, RawSensorFrame>> = CopyOnWriteArrayList()
    val physicalModelWrites: CopyOnWriteArrayList<PhysicalModelParameter> = CopyOnWriteArrayList()
    val receipts: CopyOnWriteArrayList<ChannelReceipt> = CopyOnWriteArrayList()

    override suspend fun probe(identity: EmulatorIdentity): EmulatorCapabilities {
        val channels = if (sensorsQualified && primaryTransport == TransportMode.GRPC_CONTROLLER) {
            listOf(
                ChannelCapability(SensorChannel.GPS, TransportMode.GRPC_CONTROLLER, true, true, 1.0),
                ChannelCapability(SensorChannel.ACCELEROMETER, TransportMode.GRPC_CONTROLLER, true, true, 50.0),
                ChannelCapability(SensorChannel.GYROSCOPE, TransportMode.GRPC_CONTROLLER, true, true, 50.0),
                ChannelCapability(SensorChannel.MAGNETOMETER, TransportMode.GRPC_CONTROLLER, true, true, 50.0),
            )
        } else {
            listOf(
                ChannelCapability(SensorChannel.GPS, primaryTransport, true, true, 1.0),
                ChannelCapability(SensorChannel.ACCELEROMETER, primaryTransport, false, false, null),
                ChannelCapability(SensorChannel.GYROSCOPE, primaryTransport, false, false, null),
                ChannelCapability(SensorChannel.MAGNETOMETER, primaryTransport, false, false, null),
            )
        }
        return EmulatorCapabilities(
            emulatorVersion = identity.emulatorVersion ?: "37.3.10",
            systemImageFingerprint = "google/sdk_gphone64_x86_64/emu64xa:15/AE3A/test-keys",
            descriptorSha256 = mapOf("emulator_controller.proto" to "a".repeat(64)),
            primaryTransport = primaryTransport,
            channels = channels,
            sensorOverrideReleaseQualified = sensorsQualified && primaryTransport == TransportMode.GRPC_CONTROLLER,
            probedAtHostNanos = clock.nanoTime().coerceAtLeast(1L),
        )
    }

    override suspend fun applyGps(frame: FrameIdentity, fix: GpsFix, deadlineMs: Long): ChannelReceipt {
        val submittedAt = clock.nanoTime().coerceAtLeast(1L)
        if (writeDelayMs > 0L) delay(writeDelayMs)
        lat = fix.coordinate.latitudeDegrees
        lon = fix.coordinate.longitudeDegrees
        alt = fix.coordinate.altitudeMeters ?: alt
        submittedGps.add(frame to fix)
        val ackAt = (clock.nanoTime().coerceAtLeast(submittedAt) + 1_000_000L)
        val receipt = ChannelReceipt(
            channel = SensorChannel.GPS,
            frame = frame,
            outcome = SubmissionOutcome.ACCEPTED,
            submittedAtHostNanos = submittedAt,
            completedAtHostNanos = ackAt,
        )
        receipts.add(receipt)
        return receipt
    }

    override suspend fun applySensors(frame: FrameIdentity, sensors: RawSensorFrame, deadlineMs: Long): List<ChannelReceipt> {
        val submittedAt = clock.nanoTime().coerceAtLeast(1L)
        if (writeDelayMs > 0L) delay(writeDelayMs)
        lastRawSensors = sensors
        submittedSensors.add(frame to sensors)
        val ackAt = (clock.nanoTime().coerceAtLeast(submittedAt) + 1_000_000L)
        val list = SensorChannel.REQUIRED_RAW.map { ch ->
            ChannelReceipt(
                channel = ch,
                frame = frame,
                outcome = SubmissionOutcome.ACCEPTED,
                submittedAtHostNanos = submittedAt,
                completedAtHostNanos = ackAt,
            )
        }
        receipts.addAll(list)
        return list
    }

    override suspend fun readBack(channels: Set<SensorChannel>, deadlineMs: Long): List<ChannelReadback> {
        val now = clock.nanoTime().coerceAtLeast(1L)
        return channels.map { ch ->
            when (ch) {
                SensorChannel.GPS -> ChannelReadback(ch, listOf(lat, lon, alt, 0.0, 0.0), now, ReadbackAvailability.AVAILABLE)
                SensorChannel.ACCELEROMETER -> ChannelReadback(
                    ch,
                    listOf(lastRawSensors.accelerometerMps2.x, lastRawSensors.accelerometerMps2.y, lastRawSensors.accelerometerMps2.z),
                    now,
                    if (sensorsQualified) ReadbackAvailability.AVAILABLE else ReadbackAvailability.UNSUPPORTED,
                )
                SensorChannel.GYROSCOPE -> ChannelReadback(
                    ch,
                    listOf(lastRawSensors.gyroscopeRadPerSec.x, lastRawSensors.gyroscopeRadPerSec.y, lastRawSensors.gyroscopeRadPerSec.z),
                    now,
                    if (sensorsQualified) ReadbackAvailability.AVAILABLE else ReadbackAvailability.UNSUPPORTED,
                )
                SensorChannel.MAGNETOMETER -> ChannelReadback(
                    ch,
                    listOf(lastRawSensors.magneticFieldMicrotesla.x, lastRawSensors.magneticFieldMicrotesla.y, lastRawSensors.magneticFieldMicrotesla.z),
                    now,
                    if (sensorsQualified) ReadbackAvailability.AVAILABLE else ReadbackAvailability.UNSUPPORTED,
                )
                else -> ChannelReadback(ch, emptyList(), now, ReadbackAvailability.UNSUPPORTED)
            }
        }
    }

    override suspend fun getPhysicalModel(target: PhysicalModelTarget, deadlineMs: Long): PhysicalModelParameter {
        val values = when (target) {
            PhysicalModelTarget.POSITION -> listOf(0.0, 0.0, 0.0)
            PhysicalModelTarget.ROTATION -> listOf(0.0, 0.0, 0.0)
            PhysicalModelTarget.VELOCITY -> listOf(0.0, 0.0, 0.0)
            PhysicalModelTarget.MAGNETIC_FIELD -> listOf(0.0, 25.0, -43.3)
            PhysicalModelTarget.AMBIENT_MOTION, PhysicalModelTarget.POSTURE -> listOf(0.0, 0.0, 0.0)
        }
        return PhysicalModelParameter(target, values, PhysicalModelStatus.OK)
    }

    override suspend fun setPhysicalModel(parameter: PhysicalModelParameter, deadlineMs: Long): PhysicalModelStatus {
        if (failRestorePhysicalModel) return PhysicalModelStatus.NO_SERVICE
        physicalModelWrites.add(parameter)
        return PhysicalModelStatus.OK
    }

    override fun close() = Unit
}

data class ScenarioHarness(
    val transport: SimulatedEmulatorTransport,
    val journal: RecoveryJournal,
    val gpxRepository: GpxLibraryRepository,
    val coordinator: SessionCoordinator,
    val clock: DeterministicVerificationClock,
    val emulator: EmulatorIdentity,
) : AutoCloseable {
    override fun close() {
        gpxRepository.close()
    }
}

/**
 * End-to-end scenario runner wiring real [SessionCoordinator], [SimulationCoreTimelineCompiler],
 * [RoutingHostGateway], [GpxLibraryRepository], [RecoveryJournal], and [RestoreCoordinator].
 */
object EmulatorScenarioRunner {
    fun createHarness(
        scope: CoroutineScope,
        workDir: Path,
        initialCoordinate: GeoCoordinate = GeoCoordinate(37.4220, -122.0840, 10.0),
        routingProvider: RoutingProvider = OfflineFixtureRoutingProvider(allowSyntheticGridFallback = true),
        primaryTransport: TransportMode = TransportMode.GRPC_CONTROLLER,
        sensorsQualified: Boolean = true,
        emulator: EmulatorIdentity = EmulatorIdentity(
            avdName = "Pixel_9_API_35",
            serial = "emulator-5554",
            pid = 4242L,
            bootEpochMillis = 1_700_000_000_000L,
            emulatorVersion = "37.3.10",
        ),
    ): ScenarioHarness {
        val clock = DeterministicVerificationClock()
        val transport = SimulatedEmulatorTransport(
            initialLat = initialCoordinate.latitudeDegrees,
            initialLon = initialCoordinate.longitudeDegrees,
            initialAlt = initialCoordinate.altitudeMeters ?: 10.0,
            clock = clock,
            primaryTransport = primaryTransport,
            sensorsQualified = sensorsQualified,
        )
        val journal = RecoveryJournal(workDir.resolve("recovery-journal.json"))
        val gpxRepo = GpxLibraryRepository(workDir.resolve("gpx-library"))
        val strategy = PhysicalModelRestoreStrategy(barrierDelayMs = 0L)
        val restoreCoordinator = RestoreCoordinator(
            transport = transport,
            journal = journal,
            restoreStrategy = strategy,
            clock = clock,
        )
        val coordinator = SessionCoordinator(
            scope = scope,
            transport = transport,
            journal = journal,
            gpxRepository = gpxRepo,
            timelineCompiler = SimulationCoreTimelineCompiler(routingProvider = routingProvider),
            routingGateway = RoutingHostGateway(routingProvider = routingProvider),
            restoreStrategy = strategy,
            restoreCoordinator = restoreCoordinator,
            clock = clock,
        )
        return ScenarioHarness(
            transport = transport,
            journal = journal,
            gpxRepository = gpxRepo,
            coordinator = coordinator,
            clock = clock,
            emulator = emulator,
        )
    }

    /**
     * Steps the coordinator for [totalDurationSeconds] at fixed [dtSeconds] intervals,
     * advancing [clock] in lockstep and returning recorded planned+transport samples.
     */
    suspend fun stepAndCollect(
        harness: ScenarioHarness,
        totalDurationSeconds: Double,
        dtSeconds: Double = 0.02,
        onStep: (suspend (stepIndex: Int, elapsedSeconds: Double, snapshot: SessionSnapshot) -> Unit)? = null,
    ): List<RecordedTransportSample> {
        val steps = (totalDurationSeconds / dtSeconds).toInt().coerceAtLeast(1)
        val samples = ArrayList<RecordedTransportSample>(steps)
        val dtNanos = (dtSeconds * 1_000_000_000.0).toLong()

        for (i in 1..steps) {
            harness.clock.advanceNanos(dtNanos)
            val prevGpsCount = harness.transport.submittedGps.size
            val prevSensorCount = harness.transport.submittedSensors.size
            val stepped = harness.coordinator.stepSimulationFrame(dtSeconds)
            if (!stepped) break
            yield()

            val snap = harness.coordinator.currentSnapshot()
            val frame = snap.plannedFrame
            val gpsUpdated = harness.transport.submittedGps.size > prevGpsCount
            val sensorsUpdated = harness.transport.submittedSensors.size > prevSensorCount
            val gpsEntry = harness.transport.submittedGps.lastOrNull()
            val rawEntry = harness.transport.submittedSensors.lastOrNull()

            if (frame != null && gpsEntry != null && (gpsUpdated || sensorsUpdated)) {
                val activeFrameId = if (sensorsUpdated && rawEntry != null) rawEntry.first else gpsEntry.first
                val receipt = harness.transport.receipts.lastOrNull { it.frame == activeFrameId }
                samples.add(
                    RecordedTransportSample(
                        executionTimeSeconds = frame.executionTimeSeconds,
                        plannedFrame = frame,
                        gpsFix = gpsEntry.second,
                        rawSensors = rawEntry?.takeIf { it.first == activeFrameId }?.second,
                        plannedHostTimeNanos = activeFrameId.plannedHostTimeNanos,
                        submittedAtHostNanos = receipt?.submittedAtHostNanos ?: harness.clock.nanoTime(),
                        acknowledgedAtHostNanos = receipt?.completedAtHostNanos ?: harness.clock.nanoTime(),
                        gpsUpdated = gpsUpdated,
                    ),
                )
            }
            onStep?.invoke(i, i * dtSeconds, snap)
        }
        return samples
    }
}
