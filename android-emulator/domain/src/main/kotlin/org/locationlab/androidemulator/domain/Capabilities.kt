package org.locationlab.androidemulator.domain

import kotlinx.serialization.Serializable

@Serializable
enum class TransportMode {
    GRPC_CONTROLLER,
    GRPC_INCUBATING_SENSOR,
    ADB_CONSOLE_DEGRADED,
    UNAVAILABLE,
}

@Serializable
data class ChannelCapability(
    val channel: SensorChannel,
    val transport: TransportMode,
    val writable: Boolean,
    val readable: Boolean,
    val maxQualifiedRateHz: Double? = null,
) {
    init {
        require(maxQualifiedRateHz == null || (maxQualifiedRateHz.isFinite() && maxQualifiedRateHz > 0.0))
    }
}

@Serializable
data class EmulatorCapabilities(
    val emulatorVersion: String,
    val systemImageFingerprint: String,
    val descriptorSha256: Map<String, String>,
    val primaryTransport: TransportMode,
    val channels: List<ChannelCapability>,
    val sensorOverrideReleaseQualified: Boolean,
    val probedAtHostNanos: Long,
) {
    init {
        require(emulatorVersion.isNotBlank())
        require(systemImageFingerprint.isNotBlank())
        require(descriptorSha256.values.all { it.matches(Regex("[0-9a-f]{64}")) })
        require(channels.map(ChannelCapability::channel).distinct().size == channels.size)
        require(probedAtHostNanos >= 0L)
    }

    fun capabilityFor(channel: SensorChannel): ChannelCapability? = channels.firstOrNull { it.channel == channel }

    val supportsFullSyntheticSensors: Boolean
        get() =
            SensorChannel.REQUIRED_RAW.all { capabilityFor(it)?.writable == true } &&
                sensorOverrideReleaseQualified &&
                primaryTransport !in setOf(TransportMode.ADB_CONSOLE_DEGRADED, TransportMode.UNAVAILABLE)

    val supportsLocation: Boolean
        get() = capabilityFor(SensorChannel.GPS)?.writable == true
}
