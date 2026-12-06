package org.locationlab.androidemulator.bridge

import org.locationlab.androidemulator.domain.ChannelCapability
import org.locationlab.androidemulator.domain.EmulatorCapabilities
import org.locationlab.androidemulator.domain.ReadbackAvailability
import org.locationlab.androidemulator.domain.SensorChannel
import org.locationlab.androidemulator.domain.TransportMode

/**
 * Probes emulator channels, status metadata, and physical-model restore qualification.
 * Never returns an optimistic availability boolean; builds an immutable [EmulatorCapabilities].
 */
class CapabilityProbe(
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    private val descriptorHashes: Map<String, String> = DEFAULT_DESCRIPTOR_HASHES,
    private val qualifiedVersions: Set<String> = DEFAULT_QUALIFIED_VERSIONS,
) {
    suspend fun probe(
        transport: EmulatorTransport,
        identity: EmulatorIdentity,
        statusProvider: (suspend (Long) -> EmulatorStatusInfo)? = null,
        deadlineMs: Long = EmulatorTransport.DEFAULT_READBACK_DEADLINE_MS,
    ): EmulatorCapabilities {
        val status = statusProvider?.let { provider ->
            runCatching { provider(deadlineMs) }.getOrNull()
        }
        val emulatorVersion = status?.version?.takeIf { it.isNotBlank() }
            ?: identity.emulatorVersion.ifBlank { "unknown" }

        val readbacks = transport.readBack(
            channels = setOf(
                SensorChannel.GPS,
                SensorChannel.ACCELEROMETER,
                SensorChannel.GYROSCOPE,
                SensorChannel.MAGNETOMETER,
            ),
            deadlineMs = deadlineMs,
        ).associateBy { it.channel }

        val gpsReadable = readbacks[SensorChannel.GPS]?.availability == ReadbackAvailability.AVAILABLE
        val channels = listOf(
            ChannelCapability(
                channel = SensorChannel.GPS,
                transport = TransportMode.GRPC_CONTROLLER,
                writable = gpsReadable || status != null,
                readable = gpsReadable,
                maxQualifiedRateHz = DEFAULT_GPS_RATE_HZ,
            ),
            rawChannelCapability(SensorChannel.ACCELEROMETER, readbacks[SensorChannel.ACCELEROMETER]?.availability),
            rawChannelCapability(SensorChannel.GYROSCOPE, readbacks[SensorChannel.GYROSCOPE]?.availability),
            rawChannelCapability(SensorChannel.MAGNETOMETER, readbacks[SensorChannel.MAGNETOMETER]?.availability),
        )

        val physPosition = transport.getPhysicalModel(PhysicalModelTarget.POSITION, deadlineMs)
        val physRotation = transport.getPhysicalModel(PhysicalModelTarget.ROTATION, deadlineMs)
        val physicalModelSupported =
            physPosition.status == PhysicalModelStatus.OK && physRotation.status == PhysicalModelStatus.OK

        val versionQualified = qualifiedVersions.isEmpty() ||
            qualifiedVersions.any { emulatorVersion.startsWith(it) }

        val overrideReleaseQualified = physicalModelSupported && versionQualified

        return EmulatorCapabilities(
            emulatorVersion = emulatorVersion,
            systemImageFingerprint = identity.systemImageFingerprint.ifBlank { "unknown" },
            descriptorSha256 = descriptorHashes,
            primaryTransport = TransportMode.GRPC_CONTROLLER,
            channels = channels,
            sensorOverrideReleaseQualified = overrideReleaseQualified,
            probedAtHostNanos = clock.nanoTime().coerceAtLeast(0L),
        )
    }

    private fun rawChannelCapability(
        channel: SensorChannel,
        availability: ReadbackAvailability?,
    ): ChannelCapability {
        val available = availability == ReadbackAvailability.AVAILABLE
        return ChannelCapability(
            channel = channel,
            transport = TransportMode.GRPC_CONTROLLER,
            writable = available,
            readable = available,
            maxQualifiedRateHz = if (available) DEFAULT_RAW_SENSOR_RATE_HZ else null,
        )
    }

    companion object {
        const val DEFAULT_GPS_RATE_HZ: Double = 1.0
        const val DEFAULT_RAW_SENSOR_RATE_HZ: Double = 50.0

        val DEFAULT_DESCRIPTOR_HASHES: Map<String, String> = mapOf(
            "emulator_controller.proto" to "f3d9daa7a49ac0c14de7a72440d45eefc70c28a8f650dde0210f191fb11f354c",
        )

        val DEFAULT_QUALIFIED_VERSIONS: Set<String> = setOf("37.", "36.", "35.")
    }
}
