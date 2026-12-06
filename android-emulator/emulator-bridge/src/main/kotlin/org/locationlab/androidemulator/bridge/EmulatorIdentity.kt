package org.locationlab.androidemulator.bridge

import kotlinx.serialization.Serializable
import java.security.MessageDigest

/**
 * Canonical identity of a single running Android Emulator instance.
 * Combines AVD name, console serial, OS PID, and process-start/boot epoch so that
 * PID reuse or an emulator restart produces a distinct [emulatorEpoch].
 */
@Serializable
data class EmulatorIdentity(
    val avdName: String,
    val serial: String,
    val pid: Long,
    val bootEpochMillis: Long,
    val avdPath: String? = null,
    val grpcPort: Int? = null,
    val grpcHost: String = "127.0.0.1",
    val systemImageFingerprint: String = "unknown",
    val emulatorVersion: String = "unknown",
) {
    init {
        require(avdName.isNotBlank() && avdName.length <= 256)
        require(serial.isNotBlank() && serial.startsWith("emulator-"))
        require(pid > 0L)
        require(bootEpochMillis >= 0L)
        require(grpcPort == null || grpcPort in 1..65535)
        require(grpcHost.isNotBlank())
    }

    /**
     * Stable, opaque runtime epoch identifier that changes on PID reuse,
     * serial change, AVD change, or emulator restart.
     */
    val emulatorEpoch: String
        get() = "$avdName@$serial#pid=$pid#boot=$bootEpochMillis"

    /**
     * Short deterministic fingerprint safe for logging and ticket scoping.
     */
    val epochSha256: String
        get() {
            val digest = MessageDigest.getInstance("SHA-256")
            return digest.digest(emulatorEpoch.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }

    fun isSameRuntimeInstance(other: EmulatorIdentity): Boolean =
        avdName == other.avdName &&
            serial == other.serial &&
            pid == other.pid &&
            bootEpochMillis == other.bootEpochMillis

    fun hasRestartedSince(previous: EmulatorIdentity): Boolean =
        avdName == previous.avdName && !isSameRuntimeInstance(previous)
}
