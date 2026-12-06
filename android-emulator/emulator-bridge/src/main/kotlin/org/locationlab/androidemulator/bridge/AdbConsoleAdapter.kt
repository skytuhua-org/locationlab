package org.locationlab.androidemulator.bridge

import org.locationlab.androidemulator.domain.ChannelCapability
import org.locationlab.androidemulator.domain.ChannelReadback
import org.locationlab.androidemulator.domain.ChannelReceipt
import org.locationlab.androidemulator.domain.EmulatorCapabilities
import org.locationlab.androidemulator.domain.FrameIdentity
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.ReadbackAvailability
import org.locationlab.androidemulator.domain.SensorChannel
import org.locationlab.androidemulator.domain.SubmissionOutcome
import org.locationlab.androidemulator.domain.TransportMode
import org.locationlab.androidemulator.domain.UnitConversions
import java.util.Locale

/**
 * Official `adb -s <serial> emu` degraded fallback adapter.
 *
 * Explicitly declares degraded capabilities:
 * - GPS max 1 Hz, no bearing metadata claimed (console `geo fix` lacks bearing).
 * - Raw sensors max 5 Hz.
 * - Longitude-first `geo fix` with speed converted from m/s to knots (`mps * 1.94384449244`).
 * - Bounded subprocess timeouts with orphan process-tree termination.
 * - Never wraps commands in `adb shell`.
 */
class AdbConsoleAdapter(
    private val serial: String,
    private val adbExecutable: String = "adb",
    private val subprocessRunner: SubprocessRunner = SubprocessRunner.DEFAULT,
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    private val maxSubprocessTimeoutMs: Long = DEFAULT_SUBPROCESS_TIMEOUT_MS,
) : EmulatorTransport {

    init {
        require(serial.isNotBlank() && serial.startsWith("emulator-")) {
            "AdbConsoleAdapter requires an emulator serial (emulator-<port>), got '$serial'."
        }
        require(maxSubprocessTimeoutMs > 0L)
    }

    val bearingMetadataSupported: Boolean = false

    override suspend fun probe(identity: EmulatorIdentity): EmulatorCapabilities {
        val statusResult = subprocessRunner.run(
            listOf(adbExecutable, "-s", serial, "emu", "sensor", "status"),
            maxSubprocessTimeoutMs,
        )
        val statusText = statusResult.stdout.lowercase(Locale.US)
        val sensorsEnabled = statusResult.exitCode == 0 && !statusResult.timedOut

        val accelSupported = sensorsEnabled && statusText.contains("acceleration")
        val gyroSupported = sensorsEnabled && statusText.contains("gyroscope")
        val magSupported = sensorsEnabled && statusText.contains("magnetic-field")

        val channels = listOf(
            ChannelCapability(
                channel = SensorChannel.GPS,
                transport = TransportMode.ADB_CONSOLE_DEGRADED,
                writable = true,
                readable = false, // `adb emu` has no assumed `geo get` readback
                maxQualifiedRateHz = MAX_GPS_RATE_HZ,
            ),
            ChannelCapability(
                channel = SensorChannel.ACCELEROMETER,
                transport = TransportMode.ADB_CONSOLE_DEGRADED,
                writable = accelSupported,
                readable = accelSupported,
                maxQualifiedRateHz = MAX_SENSOR_RATE_HZ,
            ),
            ChannelCapability(
                channel = SensorChannel.GYROSCOPE,
                transport = TransportMode.ADB_CONSOLE_DEGRADED,
                writable = gyroSupported,
                readable = gyroSupported,
                maxQualifiedRateHz = MAX_SENSOR_RATE_HZ,
            ),
            ChannelCapability(
                channel = SensorChannel.MAGNETOMETER,
                transport = TransportMode.ADB_CONSOLE_DEGRADED,
                writable = magSupported,
                readable = magSupported,
                maxQualifiedRateHz = MAX_SENSOR_RATE_HZ,
            ),
        )

        return EmulatorCapabilities(
            emulatorVersion = identity.emulatorVersion.ifBlank { "adb-console-fallback" },
            systemImageFingerprint = identity.systemImageFingerprint.ifBlank { "unknown" },
            descriptorSha256 = emptyMap(),
            primaryTransport = TransportMode.ADB_CONSOLE_DEGRADED,
            channels = channels,
            sensorOverrideReleaseQualified = false,
            probedAtHostNanos = clock.nanoTime().coerceAtLeast(0L),
        )
    }

    override suspend fun applyGps(
        frame: FrameIdentity,
        fix: GpsFix,
        deadlineMs: Long,
    ): ChannelReceipt {
        val submittedAt = clock.nanoTime().coerceAtLeast(0L)
        val cmd = formatGeoFixCommand(adbExecutable, serial, fix)
        val timeout = deadlineMs.coerceIn(1L, maxSubprocessTimeoutMs)
        val result = subprocessRunner.run(cmd, timeout)
        val completedAt = clock.nanoTime().coerceAtLeast(submittedAt)

        return when {
            result.timedOut -> ChannelReceipt(
                channel = SensorChannel.GPS,
                frame = frame,
                outcome = SubmissionOutcome.TIMED_OUT,
                submittedAtHostNanos = submittedAt,
                completedAtHostNanos = completedAt,
                errorCode = "ADB_EMU_TIMEOUT",
            )
            result.exitCode == 0 && !result.stdout.contains("KO:", ignoreCase = true) -> ChannelReceipt(
                channel = SensorChannel.GPS,
                frame = frame,
                outcome = SubmissionOutcome.ACCEPTED,
                submittedAtHostNanos = submittedAt,
                completedAtHostNanos = completedAt,
            )
            else -> ChannelReceipt(
                channel = SensorChannel.GPS,
                frame = frame,
                outcome = SubmissionOutcome.REJECTED,
                submittedAtHostNanos = submittedAt,
                completedAtHostNanos = completedAt,
                errorCode = "ADB_EMU_ERROR_${result.exitCode}",
            )
        }
    }

    override suspend fun applySensors(
        frame: FrameIdentity,
        sensors: RawSensorFrame,
        deadlineMs: Long,
    ): List<ChannelReceipt> {
        val timeout = deadlineMs.coerceIn(1L, maxSubprocessTimeoutMs)
        val ordered = listOf(
            Triple(SensorChannel.ACCELEROMETER, "acceleration", sensors.accelerometerMps2),
            Triple(SensorChannel.GYROSCOPE, "gyroscope", sensors.gyroscopeRadPerSec),
            Triple(SensorChannel.MAGNETOMETER, "magnetic-field", sensors.magneticFieldMicrotesla),
        )
        return ordered.map { (channel, emuSensorName, vec) ->
            val submittedAt = clock.nanoTime().coerceAtLeast(0L)
            val cmd = formatSensorSetCommand(adbExecutable, serial, emuSensorName, vec.x, vec.y, vec.z)
            val result = subprocessRunner.run(cmd, timeout)
            val completedAt = clock.nanoTime().coerceAtLeast(submittedAt)
            when {
                result.timedOut -> ChannelReceipt(
                    channel = channel,
                    frame = frame,
                    outcome = SubmissionOutcome.TIMED_OUT,
                    submittedAtHostNanos = submittedAt,
                    completedAtHostNanos = completedAt,
                    errorCode = "ADB_EMU_TIMEOUT",
                )
                result.exitCode == 0 && !result.stdout.contains("KO:", ignoreCase = true) -> ChannelReceipt(
                    channel = channel,
                    frame = frame,
                    outcome = SubmissionOutcome.ACCEPTED,
                    submittedAtHostNanos = submittedAt,
                    completedAtHostNanos = completedAt,
                )
                else -> ChannelReceipt(
                    channel = channel,
                    frame = frame,
                    outcome = SubmissionOutcome.REJECTED,
                    submittedAtHostNanos = submittedAt,
                    completedAtHostNanos = completedAt,
                    errorCode = "ADB_EMU_ERROR_${result.exitCode}",
                )
            }
        }
    }

    override suspend fun readBack(
        channels: Set<SensorChannel>,
        deadlineMs: Long,
    ): List<ChannelReadback> {
        val timeout = deadlineMs.coerceIn(1L, maxSubprocessTimeoutMs)
        return channels.map { channel ->
            val now = clock.nanoTime().coerceAtLeast(0L)
            val sensorName = when (channel) {
                SensorChannel.ACCELEROMETER -> "acceleration"
                SensorChannel.GYROSCOPE -> "gyroscope"
                SensorChannel.MAGNETOMETER -> "magnetic-field"
                else -> null
            }
            if (sensorName == null) {
                ChannelReadback(
                    channel = channel,
                    values = emptyList(),
                    readAtHostNanos = now,
                    availability = ReadbackAvailability.UNSUPPORTED,
                )
            } else {
                val res = subprocessRunner.run(
                    listOf(adbExecutable, "-s", serial, "emu", "sensor", "get", sensorName),
                    timeout,
                )
                val readAt = clock.nanoTime().coerceAtLeast(now)
                if (res.timedOut || res.exitCode != 0) {
                    ChannelReadback(
                        channel = channel,
                        values = emptyList(),
                        readAtHostNanos = readAt,
                        availability = ReadbackAvailability.UNAVAILABLE,
                    )
                } else {
                    val parsed = parseSensorGetOutput(res.stdout)
                    if (parsed != null) {
                        ChannelReadback(
                            channel = channel,
                            values = parsed,
                            readAtHostNanos = readAt,
                            availability = ReadbackAvailability.AVAILABLE,
                        )
                    } else {
                        ChannelReadback(
                            channel = channel,
                            values = emptyList(),
                            readAtHostNanos = readAt,
                            availability = ReadbackAvailability.UNCERTAIN,
                        )
                    }
                }
            }
        }
    }

    override suspend fun getPhysicalModel(
        target: PhysicalModelTarget,
        deadlineMs: Long,
    ): PhysicalModelParameter = PhysicalModelParameter(
        target = target,
        values = emptyList(),
        status = PhysicalModelStatus.UNSUPPORTED,
    )

    override suspend fun setPhysicalModel(
        parameter: PhysicalModelParameter,
        deadlineMs: Long,
    ): PhysicalModelStatus = PhysicalModelStatus.UNSUPPORTED

    override fun close() {
        // Stateless subprocess adapter; nothing to close.
    }

    companion object {
        const val MAX_GPS_RATE_HZ: Double = 1.0
        const val MAX_SENSOR_RATE_HZ: Double = 5.0
        const val DEFAULT_SUBPROCESS_TIMEOUT_MS: Long = 2_000L

        /**
         * Formats `adb -s <serial> emu geo fix <longitude> <latitude> <altitude> <satellites> <velocity_knots>`.
         * Note: `geo fix` takes LONGITUDE FIRST and velocity in KNOTS (`mps * 1.94384449244`),
         * and does NOT accept bearing.
         */
        fun formatGeoFixCommand(adbExecutable: String, serial: String, fix: GpsFix): List<String> {
            val lon = formatDouble(fix.coordinate.longitudeDegrees)
            val lat = formatDouble(fix.coordinate.latitudeDegrees)
            val alt = formatDouble(fix.coordinate.altitudeMeters ?: 0.0)
            val sats = fix.satellites.toString()
            val knots = formatDouble(UnitConversions.mpsToKnots(fix.speed.metersPerSecond))
            return listOf(adbExecutable, "-s", serial, "emu", "geo", "fix", lon, lat, alt, sats, knots)
        }

        fun formatSensorSetCommand(
            adbExecutable: String,
            serial: String,
            emuSensorName: String,
            x: Double,
            y: Double,
            z: Double,
        ): List<String> {
            val payload = "${formatDouble(x)}:${formatDouble(y)}:${formatDouble(z)}"
            return listOf(adbExecutable, "-s", serial, "emu", "sensor", "set", emuSensorName, payload)
        }

        fun parseSensorGetOutput(stdout: String): List<Double>? {
            val match = Regex("(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?):(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?):(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)")
                .find(stdout) ?: return null
            val values = listOf(
                match.groupValues[1].toDoubleOrNull(),
                match.groupValues[2].toDoubleOrNull(),
                match.groupValues[3].toDoubleOrNull(),
            )
            if (values.any { it == null || !it.isFinite() }) return null
            return values.filterNotNull()
        }

        private fun formatDouble(value: Double): String =
            String.format(Locale.US, "%.8f", value).trimEnd('0').trimEnd('.')
                .let { if (it == "-0" || it.isEmpty()) "0" else it }
    }
}
