package org.locationlab.androidemulator.bridge

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.FrameIdentity
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.SensorChannel
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.SubmissionOutcome
import org.locationlab.androidemulator.domain.TransportMode
import org.locationlab.androidemulator.domain.Vec3

class AdbConsoleAdapterTest {

    private val identity = EmulatorIdentity(
        avdName = "Pixel_9_API_35",
        serial = "emulator-5554",
        pid = 1234L,
        bootEpochMillis = 1000L,
    )

    private val frame = FrameIdentity(
        session = SessionIdentity("s1", identity.emulatorEpoch, 1L, 1L),
        sequence = 1L,
        plannedHostTimeNanos = 1_000_000L,
    )

    @Test
    fun `formats geo fix longitude-first with knots speed and never uses adb shell`() = runTest {
        val commands = mutableListOf<List<String>>()
        val adapter = AdbConsoleAdapter(
            serial = "emulator-5554",
            adbExecutable = "adb",
            subprocessRunner = SubprocessRunner { cmd, _ ->
                commands += cmd
                SubprocessResult(exitCode = 0, stdout = "OK\n", stderr = "")
            },
            clock = MonotonicClock { 5_000_000L },
        )

        val fix = GpsFix(
            coordinate = GeoCoordinate(latitudeDegrees = 37.422, longitudeDegrees = -122.084, altitudeMeters = 10.0),
            speed = Speed(10.0), // 10 m/s == 19.43844492 knots
            bearingDegrees = 90.0,
            satellites = 8,
        )

        val receipt = adapter.applyGps(frame, fix)
        assertEquals(SubmissionOutcome.ACCEPTED, receipt.outcome)
        assertEquals(1, commands.size)

        val cmd = commands[0]
        assertFalse(cmd.contains("shell"))
        assertEquals(listOf("adb", "-s", "emulator-5554", "emu", "geo", "fix"), cmd.take(6))
        assertEquals("-122.084", cmd[6]) // longitude first
        assertEquals("37.422", cmd[7])   // latitude second
        assertEquals("10", cmd[8])       // altitude
        assertEquals("8", cmd[9])        // satellites
        val knots = cmd[10].toDouble()
        assertEquals(19.4384449244, knots, 1e-6)
        assertFalse(adapter.bearingMetadataSupported)
    }

    @Test
    fun `declares degraded capabilities with 1 Hz GPS, 5 Hz sensors, and unqualified override release`() = runTest {
        val adapter = AdbConsoleAdapter(
            serial = "emulator-5554",
            subprocessRunner = SubprocessRunner { _, _ ->
                SubprocessResult(
                    exitCode = 0,
                    stdout = "acceleration: enabled.\ngyroscope: enabled.\nmagnetic-field: enabled.\nOK\n",
                    stderr = "",
                )
            },
            clock = MonotonicClock { 10_000L },
        )

        val caps = adapter.probe(identity)
        assertEquals(TransportMode.ADB_CONSOLE_DEGRADED, caps.primaryTransport)
        assertFalse(caps.sensorOverrideReleaseQualified)
        assertFalse(caps.supportsFullSyntheticSensors)
        assertTrue(caps.supportsLocation)
        assertEquals(1.0, caps.capabilityFor(SensorChannel.GPS)?.maxQualifiedRateHz)
        assertEquals(false, caps.capabilityFor(SensorChannel.GPS)?.readable)
        assertEquals(5.0, caps.capabilityFor(SensorChannel.ACCELEROMETER)?.maxQualifiedRateHz)
        assertEquals(5.0, caps.capabilityFor(SensorChannel.GYROSCOPE)?.maxQualifiedRateHz)
        assertEquals(5.0, caps.capabilityFor(SensorChannel.MAGNETOMETER)?.maxQualifiedRateHz)
    }

    @Test
    fun `reports TIMED_OUT when subprocess exceeds bounded timeout and formats sensor set`() = runTest {
        val commands = mutableListOf<List<String>>()
        val adapter = AdbConsoleAdapter(
            serial = "emulator-5554",
            subprocessRunner = SubprocessRunner { cmd, _ ->
                commands += cmd
                if (cmd.contains("gyroscope")) {
                    SubprocessResult(exitCode = -1, stdout = "", stderr = "", timedOut = true)
                } else {
                    SubprocessResult(exitCode = 0, stdout = "OK\n", stderr = "")
                }
            },
            clock = MonotonicClock { 1_000L },
        )

        val receipts = adapter.applySensors(
            frame,
            RawSensorFrame(
                accelerometerMps2 = Vec3(0.0, 0.0, 9.80665),
                gyroscopeRadPerSec = Vec3(0.0, 0.0, -0.1),
                magneticFieldMicrotesla = Vec3(0.0, 25.0, -43.30127),
            ),
        )

        assertEquals(3, receipts.size)
        assertEquals(SubmissionOutcome.ACCEPTED, receipts[0].outcome)
        assertEquals(SubmissionOutcome.TIMED_OUT, receipts[1].outcome)
        assertEquals(SubmissionOutcome.ACCEPTED, receipts[2].outcome)
        assertEquals("0:0:9.80665", commands[0].last())
        assertEquals("0:0:-0.1", commands[1].last())
        assertEquals("0:25:-43.30127", commands[2].last())
    }
}
