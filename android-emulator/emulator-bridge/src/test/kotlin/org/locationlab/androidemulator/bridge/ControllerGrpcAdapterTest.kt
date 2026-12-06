package org.locationlab.androidemulator.bridge

import io.grpc.Status
import io.grpc.StatusRuntimeException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.FrameIdentity
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.SensorChannel
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.SubmissionOutcome
import org.locationlab.androidemulator.domain.Vec3
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ControllerGrpcAdapterTest {

    private val frame = FrameIdentity(
        session = SessionIdentity("s1", "epoch-1", 1L, 1L),
        sequence = 1L,
        plannedHostTimeNanos = 1_000_000L,
    )

    private val sampleSensors = RawSensorFrame(
        accelerometerMps2 = Vec3(0.1, -0.2, 9.81),
        gyroscopeRadPerSec = Vec3(0.01, 0.02, -0.03),
        magneticFieldMicrotesla = Vec3(0.0, 25.0, -43.3),
    )

    @Test
    fun `applySensors dispatches all three channels concurrently and preserves deterministic receipt order`() = runTest {
        val allThreeEntered = CountDownLatch(3)
        val observedConcurrency = AtomicBoolean(false)
        val activeCalls = AtomicInteger(0)
        val maxConcurrentCalls = AtomicInteger(0)

        val rpcClient = object : StubRpcClient() {
            override fun setSensor(value: WireSensorValue, deadlineMs: Long) {
                val cur = activeCalls.incrementAndGet()
                maxConcurrentCalls.accumulateAndGet(cur, Math::max)
                try {
                    allThreeEntered.countDown()
                    if (allThreeEntered.await(2, TimeUnit.SECONDS)) {
                        observedConcurrency.set(true)
                    }
                    // Stagger completion order so MAGNETIC_FIELD finishes first and ACCELERATION finishes last
                    val delayMs = when (value.target) {
                        WireSensorTarget.ACCELERATION -> 30L
                        WireSensorTarget.GYROSCOPE -> 15L
                        WireSensorTarget.MAGNETIC_FIELD -> 0L
                        WireSensorTarget.ORIENTATION -> 0L
                    }
                    if (delayMs > 0L) Thread.sleep(delayMs)
                } finally {
                    activeCalls.decrementAndGet()
                }
            }
        }

        val adapter = ControllerGrpcAdapter(
            rpcClient = rpcClient,
            clock = MonotonicClock { 10_000_000L },
        )

        val receipts = adapter.applySensors(frame, sampleSensors, deadlineMs = 250L)

        assertTrue(observedConcurrency.get(), "Expected all 3 setSensor RPCs to execute concurrently")
        assertEquals(3, maxConcurrentCalls.get())
        assertEquals(
            listOf(SensorChannel.ACCELEROMETER, SensorChannel.GYROSCOPE, SensorChannel.MAGNETOMETER),
            receipts.map { it.channel },
        )
        assertTrue(receipts.all { it.outcome == SubmissionOutcome.ACCEPTED })
    }

    @Test
    fun `applySensors isolates partial failures per channel while preserving receipt order`() = runTest {
        val rpcClient = object : StubRpcClient() {
            override fun setSensor(value: WireSensorValue, deadlineMs: Long) {
                when (value.target) {
                    WireSensorTarget.ACCELERATION -> Unit
                    WireSensorTarget.GYROSCOPE -> throw StatusRuntimeException(Status.DEADLINE_EXCEEDED)
                    WireSensorTarget.MAGNETIC_FIELD -> throw IllegalStateException("transport glitch")
                    WireSensorTarget.ORIENTATION -> Unit
                }
            }
        }

        val adapter = ControllerGrpcAdapter(
            rpcClient = rpcClient,
            clock = MonotonicClock { 20_000_000L },
        )

        val receipts = adapter.applySensors(frame, sampleSensors, deadlineMs = 250L)

        assertEquals(
            listOf(SensorChannel.ACCELEROMETER, SensorChannel.GYROSCOPE, SensorChannel.MAGNETOMETER),
            receipts.map { it.channel },
        )
        assertEquals(SubmissionOutcome.ACCEPTED, receipts[0].outcome)
        assertEquals(SubmissionOutcome.TIMED_OUT, receipts[1].outcome)
        assertEquals("GRPC_DEADLINE_EXCEEDED", receipts[1].errorCode)
        assertEquals(SubmissionOutcome.REJECTED, receipts[2].outcome)
        assertEquals("GRPC_ERROR_IllegalStateException", receipts[2].errorCode)
    }

    private open class StubRpcClient : EmulatorControllerRpcClient {
        override fun setGps(state: WireGpsState, deadlineMs: Long) = Unit
        override fun getGps(deadlineMs: Long): WireGpsState = WireGpsState()
        override fun setSensor(value: WireSensorValue, deadlineMs: Long) = Unit
        override fun getSensor(target: WireSensorTarget, deadlineMs: Long): WireSensorValue = WireSensorValue(target)
        override fun getPhysicalModel(target: PhysicalModelTarget, deadlineMs: Long): WirePhysicalModelValue =
            WirePhysicalModelValue(target)
        override fun setPhysicalModel(value: WirePhysicalModelValue, deadlineMs: Long) = Unit
        override fun getStatus(deadlineMs: Long): EmulatorStatusInfo =
            EmulatorStatusInfo(version = "37.3.10", uptimeMillis = 1_000L, booted = true)
        override fun close() = Unit
    }
}
