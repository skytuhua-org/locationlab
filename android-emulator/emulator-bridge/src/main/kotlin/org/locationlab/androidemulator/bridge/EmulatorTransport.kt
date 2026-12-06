package org.locationlab.androidemulator.bridge

import org.locationlab.androidemulator.domain.ChannelReadback
import org.locationlab.androidemulator.domain.ChannelReceipt
import org.locationlab.androidemulator.domain.EmulatorCapabilities
import org.locationlab.androidemulator.domain.FrameIdentity
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.SensorChannel
import java.io.Closeable

fun interface MonotonicClock {
    fun nanoTime(): Long

    companion object {
        val SYSTEM = MonotonicClock { System.nanoTime() }
    }
}

enum class PhysicalModelTarget(val protoNumber: Int) {
    POSITION(0),
    ROTATION(1),
    MAGNETIC_FIELD(2),
    VELOCITY(8),
    AMBIENT_MOTION(9),
    POSTURE(16),
}

enum class PhysicalModelStatus {
    OK,
    NO_SERVICE,
    DISABLED,
    UNKNOWN,
    UNSUPPORTED,
}

data class PhysicalModelParameter(
    val target: PhysicalModelTarget,
    val values: List<Double>,
    val status: PhysicalModelStatus = PhysicalModelStatus.OK,
) {
    init {
        require(values.all(Double::isFinite))
    }
}

data class EmulatorStatusInfo(
    val version: String,
    val uptimeMillis: Long,
    val booted: Boolean,
    val hardwareConfig: Map<String, String> = emptyMap(),
)

/**
 * Clean transport boundary for talking to a local official Android Emulator.
 * Raw protobufs and subprocess details never cross this interface.
 */
interface EmulatorTransport : Closeable {
    suspend fun probe(identity: EmulatorIdentity): EmulatorCapabilities

    suspend fun applyGps(
        frame: FrameIdentity,
        fix: GpsFix,
        deadlineMs: Long = DEFAULT_WRITE_DEADLINE_MS,
    ): ChannelReceipt

    suspend fun applySensors(
        frame: FrameIdentity,
        sensors: RawSensorFrame,
        deadlineMs: Long = DEFAULT_WRITE_DEADLINE_MS,
    ): List<ChannelReceipt>

    suspend fun readBack(
        channels: Set<SensorChannel>,
        deadlineMs: Long = DEFAULT_READBACK_DEADLINE_MS,
    ): List<ChannelReadback>

    suspend fun getPhysicalModel(
        target: PhysicalModelTarget,
        deadlineMs: Long = DEFAULT_READBACK_DEADLINE_MS,
    ): PhysicalModelParameter

    suspend fun setPhysicalModel(
        parameter: PhysicalModelParameter,
        deadlineMs: Long = DEFAULT_READBACK_DEADLINE_MS,
    ): PhysicalModelStatus

    override fun close()

    companion object {
        const val DEFAULT_WRITE_DEADLINE_MS: Long = 250L
        const val DEFAULT_READBACK_DEADLINE_MS: Long = 2_000L
    }
}
