package org.locationlab.androidemulator.domain

import kotlinx.serialization.Serializable

@Serializable
enum class SensorChannel(val isRequiredRaw: Boolean, val isInjectable: Boolean) {
    GPS(false, true),
    ACCELEROMETER(true, true),
    GYROSCOPE(true, true),
    MAGNETOMETER(true, true),
    LINEAR_ACCELERATION(false, false),
    GRAVITY(false, false),
    ROTATION_VECTOR(false, false),
    ;

    companion object {
        val REQUIRED_RAW = setOf(ACCELEROMETER, GYROSCOPE, MAGNETOMETER)
    }
}

@Serializable
data class RawSensorFrame(
    val accelerometerMps2: Vec3,
    val gyroscopeRadPerSec: Vec3,
    val magneticFieldMicrotesla: Vec3,
)

/**
 * Modeled values are model output and are never evidence of guest sensor truth.
 */
@Serializable
data class ModeledVirtualSensors(
    val gravityMps2: Vec3,
    val linearAccelerationMps2: Vec3,
    val rotationVector: Quaternion,
)

@Serializable
data class GpsFix(
    val coordinate: GeoCoordinate,
    val speed: Speed,
    val bearingDegrees: Double,
    val satellites: Int = 8,
) {
    init {
        require(bearingDegrees.isFinite() && bearingDegrees >= 0.0 && bearingDegrees < 360.0)
        require(satellites in 0..64)
    }
}

@Serializable
data class FrameIdentity(
    val session: SessionIdentity,
    val sequence: Long,
    val plannedHostTimeNanos: Long,
) {
    init {
        require(sequence >= 0L)
        require(plannedHostTimeNanos >= 0L)
    }
}

@Serializable
data class SensorBundle(
    val frame: FrameIdentity,
    val gps: GpsFix?,
    val raw: RawSensorFrame?,
    val modeled: ModeledVirtualSensors? = null,
) {
    init {
        require(gps != null || raw != null)
    }
}

@Serializable
enum class SubmissionOutcome {
    ACCEPTED,
    REJECTED,
    TIMED_OUT,
    CANCELLED_UNKNOWN,
    NOT_ATTEMPTED,
}

/**
 * ACCEPTED is a transport acknowledgement only, never guest delivery.
 */
@Serializable
data class ChannelReceipt(
    val channel: SensorChannel,
    val frame: FrameIdentity,
    val outcome: SubmissionOutcome,
    val submittedAtHostNanos: Long,
    val completedAtHostNanos: Long?,
    val errorCode: String? = null,
) {
    init {
        require(submittedAtHostNanos >= 0L)
        require(completedAtHostNanos == null || completedAtHostNanos >= submittedAtHostNanos)
    }
}

@Serializable
enum class ReadbackAvailability {
    AVAILABLE,
    UNAVAILABLE,
    UNSUPPORTED,
    UNCERTAIN,
}

/**
 * Readback has no emulator sample timestamp because the transport cannot establish one.
 */
@Serializable
data class ChannelReadback(
    val channel: SensorChannel,
    val values: List<Double>,
    val readAtHostNanos: Long,
    val availability: ReadbackAvailability,
) {
    init {
        require(values.all(Double::isFinite))
        require(readAtHostNanos >= 0L)
    }
}

@Serializable
data class GuestObservation(
    val channel: SensorChannel,
    val values: List<Double>,
    val guestElapsedRealtimeNanos: Long,
    val receivedAtHostNanos: Long,
    val clockAlignmentUncertaintyNanos: Long,
) {
    init {
        require(values.all(Double::isFinite))
        require(guestElapsedRealtimeNanos >= 0L)
        require(receivedAtHostNanos >= 0L)
        require(clockAlignmentUncertaintyNanos >= 0L)
    }
}
