package org.locationlab.androidemulator.host

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.bridge.EmulatorIdentity
import org.locationlab.androidemulator.bridge.EmulatorTransport
import org.locationlab.androidemulator.bridge.PhysicalModelParameter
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
import org.locationlab.androidemulator.domain.SensorBundle
import org.locationlab.androidemulator.domain.SensorChannel
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.SubmissionOutcome
import org.locationlab.androidemulator.domain.TransportMode
import org.locationlab.androidemulator.domain.Vec3
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class FrameDispatcherFaultTest {

    private class FakeClock(var nanos: Long = 1_000_000L, var millis: Long = 1_700_000_000_000L) : HostClock {
        override fun nanoTime(): Long = nanos
        override fun currentTimeMillis(): Long = millis
        override suspend fun delayNanos(nanos: Long) {
            this.nanos += nanos
        }
    }

    private fun sampleBundle(identity: SessionIdentity, seq: Long): SensorBundle = SensorBundle(
        frame = FrameIdentity(identity, seq, seq * 20_000_000L),
        gps = GpsFix(GeoCoordinate(37.422, -122.084), Speed(5.0), 0.0),
        raw = RawSensorFrame(Vec3(0.0, 0.0, 9.80665), Vec3.ZERO, Vec3(0.0, 25.0, -43.3)),
    )

    @Test
    fun `coalesces pending bundles so at most 1 is in flight and 1 pending`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val dispatchedSeqs = CopyOnWriteArrayList<Long>()
        val activeInFlight = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)

        val transport = object : StubTransport() {
            override suspend fun applyGps(frame: FrameIdentity, fix: GpsFix, deadlineMs: Long): ChannelReceipt {
                val cur = activeInFlight.incrementAndGet()
                maxConcurrent.accumulateAndGet(cur, Math::max)
                if (frame.sequence == 1L) gate.await()
                dispatchedSeqs += frame.sequence
                activeInFlight.decrementAndGet()
                return ChannelReceipt(SensorChannel.GPS, frame, SubmissionOutcome.ACCEPTED, 100L, 200L)
            }
        }

        val session = SessionIdentity("s1", "epoch-1", 1L, 1L)
        val dispatcher = FrameDispatcher(
            scope = this,
            transport = transport,
            currentIdentityProvider = { session },
            clock = FakeClock(),
        )

        dispatcher.submit(sampleBundle(session, 1L))
        // Let frame 1 enter applyGps
        delay(10)
        // Submit frames 2, 3, 4, 5 while frame 1 is blocked; 2, 3, 4 should be coalesced into 5
        dispatcher.submit(sampleBundle(session, 2L))
        dispatcher.submit(sampleBundle(session, 3L))
        dispatcher.submit(sampleBundle(session, 4L))
        dispatcher.submit(sampleBundle(session, 5L))

        gate.complete(Unit)
        advanceUntilIdle()
        dispatcher.drainInFlight()

        assertEquals(1, maxConcurrent.get())
        assertEquals(listOf(1L, 5L), dispatchedSeqs)
        assertTrue(dispatcher.metrics().coalescedBundles >= 3L)
    }

    @Test
    fun `drops stale generation before dispatch and after await without retrying`() = runTest {
        val gpsStarted = CompletableDeferred<Unit>()
        val releaseGps = CompletableDeferred<Unit>()
        var sensorCalls = 0
        val receivedReceipts = CopyOnWriteArrayList<ChannelReceipt>()

        val transport = object : StubTransport() {
            override suspend fun applyGps(frame: FrameIdentity, fix: GpsFix, deadlineMs: Long): ChannelReceipt {
                gpsStarted.complete(Unit)
                releaseGps.await()
                return ChannelReceipt(SensorChannel.GPS, frame, SubmissionOutcome.ACCEPTED, 100L, 200L)
            }

            override suspend fun applySensors(frame: FrameIdentity, sensors: RawSensorFrame, deadlineMs: Long): List<ChannelReceipt> {
                sensorCalls += 1
                return SensorChannel.REQUIRED_RAW.map {
                    ChannelReceipt(it, frame, SubmissionOutcome.ACCEPTED, 100L, 200L)
                }
            }
        }

        var currentSession = SessionIdentity("s1", "epoch-1", 1L, 1L)
        val dispatcher = FrameDispatcher(
            scope = this,
            transport = transport,
            currentIdentityProvider = { currentSession },
            clock = FakeClock(),
            onReceipts = { receivedReceipts += it },
        )

        // Submit stale bundle immediately -> rejected before dispatch
        val staleSession = SessionIdentity("s1", "epoch-1", 0L, 1L)
        assertFalse(dispatcher.submit(sampleBundle(staleSession, 0L)))

        // Submit valid bundle 1, wait until applyGps is suspended, then bump generation (simulating Stop/Restore)
        assertTrue(dispatcher.submit(sampleBundle(currentSession, 1L)))
        gpsStarted.await()
        currentSession = currentSession.nextGeneration()
        releaseGps.complete(Unit)
        dispatcher.drainInFlight()

        // After GPS returned, generation check MUST prevent applySensors and receipt emission
        assertEquals(0, sensorCalls)
        assertTrue(receivedReceipts.isEmpty())
        assertTrue(dispatcher.metrics().droppedStaleBundles >= 2L)
    }

    @Test
    fun `surfaces partial sensor failure per channel and triggers safety pause on 250ms stall`() = runTest {
        val clock = FakeClock(nanos = 1_000_000_000L)
        val receipts = CopyOnWriteArrayList<ChannelReceipt>()
        val pauseReasons = CopyOnWriteArrayList<String>()

        val transport = object : StubTransport() {
            override suspend fun applyGps(frame: FrameIdentity, fix: GpsFix, deadlineMs: Long): ChannelReceipt {
                clock.nanos += 260_000_000L // Simulate 260ms stall
                return ChannelReceipt(SensorChannel.GPS, frame, SubmissionOutcome.ACCEPTED, 100L, 200L)
            }

            override suspend fun applySensors(frame: FrameIdentity, sensors: RawSensorFrame, deadlineMs: Long): List<ChannelReceipt> =
                listOf(
                    ChannelReceipt(SensorChannel.ACCELEROMETER, frame, SubmissionOutcome.ACCEPTED, 100L, 200L),
                    ChannelReceipt(SensorChannel.GYROSCOPE, frame, SubmissionOutcome.TIMED_OUT, 100L, 200L, errorCode = "DEADLINE"),
                    ChannelReceipt(SensorChannel.MAGNETOMETER, frame, SubmissionOutcome.ACCEPTED, 100L, 200L),
                )
        }

        val session = SessionIdentity("s1", "epoch-1", 1L, 1L)
        val dispatcher = FrameDispatcher(
            scope = this,
            transport = transport,
            currentIdentityProvider = { session },
            clock = clock,
            onReceipts = { receipts += it },
            onSafetyPause = { pauseReasons += it },
        )

        dispatcher.submit(sampleBundle(session, 1L))
        advanceUntilIdle()
        dispatcher.drainInFlight()

        assertEquals(4, receipts.size)
        assertEquals(SubmissionOutcome.TIMED_OUT, receipts.first { it.channel == SensorChannel.GYROSCOPE }.outcome)
        assertEquals(1, pauseReasons.size)
        assertEquals(1L, dispatcher.metrics().stallPauseCount)
    }

    @Test
    fun `coalescing an IMU-only bundle preserves a pending GPS fix`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val dispatchedGpsSeqs = CopyOnWriteArrayList<Long>()
        val dispatchedImuSeqs = CopyOnWriteArrayList<Long>()

        val transport = object : StubTransport() {
            override suspend fun applyGps(frame: FrameIdentity, fix: GpsFix, deadlineMs: Long): ChannelReceipt {
                if (frame.sequence == 1L) gate.await()
                dispatchedGpsSeqs += frame.sequence
                return ChannelReceipt(SensorChannel.GPS, frame, SubmissionOutcome.ACCEPTED, 100L, 200L)
            }

            override suspend fun applySensors(frame: FrameIdentity, sensors: RawSensorFrame, deadlineMs: Long): List<ChannelReceipt> {
                dispatchedImuSeqs += frame.sequence
                return SensorChannel.REQUIRED_RAW.map {
                    ChannelReceipt(it, frame, SubmissionOutcome.ACCEPTED, 100L, 200L)
                }
            }
        }

        val session = SessionIdentity("s1", "epoch-1", 1L, 1L)
        val dispatcher = FrameDispatcher(
            scope = this,
            transport = transport,
            currentIdentityProvider = { session },
            clock = FakeClock(),
        )

        // Frame 1 (in flight)
        dispatcher.submit(sampleBundle(session, 1L))
        delay(10)
        // Frame 2 has GPS + IMU; Frame 3 is IMU-only (gps == null) and coalesces Frame 2
        dispatcher.submit(sampleBundle(session, 2L))
        dispatcher.submit(sampleBundle(session, 3L).copy(gps = null))

        gate.complete(Unit)
        advanceUntilIdle()
        dispatcher.drainInFlight()

        assertEquals(listOf(1L, 3L), dispatchedImuSeqs.toList())
        assertEquals(listOf(1L, 3L), dispatchedGpsSeqs.toList())
    }

    private open class StubTransport : EmulatorTransport {
        override suspend fun probe(identity: EmulatorIdentity): EmulatorCapabilities = EmulatorCapabilities(
            emulatorVersion = "37.3.10",
            systemImageFingerprint = "test-fp",
            descriptorSha256 = emptyMap(),
            primaryTransport = TransportMode.GRPC_CONTROLLER,
            channels = listOf(ChannelCapability(SensorChannel.GPS, TransportMode.GRPC_CONTROLLER, true, true, 1.0)),
            sensorOverrideReleaseQualified = true,
            probedAtHostNanos = 1L,
        )

        override suspend fun applyGps(frame: FrameIdentity, fix: GpsFix, deadlineMs: Long): ChannelReceipt =
            ChannelReceipt(SensorChannel.GPS, frame, SubmissionOutcome.ACCEPTED, 1L, 2L)

        override suspend fun applySensors(frame: FrameIdentity, sensors: RawSensorFrame, deadlineMs: Long): List<ChannelReceipt> =
            SensorChannel.REQUIRED_RAW.map { ChannelReceipt(it, frame, SubmissionOutcome.ACCEPTED, 1L, 2L) }

        override suspend fun readBack(channels: Set<SensorChannel>, deadlineMs: Long): List<ChannelReadback> = emptyList()

        override suspend fun getPhysicalModel(target: PhysicalModelTarget, deadlineMs: Long): PhysicalModelParameter =
            PhysicalModelParameter(target, listOf(0.0, 0.0, 0.0), PhysicalModelStatus.OK)

        override suspend fun setPhysicalModel(parameter: PhysicalModelParameter, deadlineMs: Long): PhysicalModelStatus =
            PhysicalModelStatus.OK

        override fun close() = Unit
    }
}
