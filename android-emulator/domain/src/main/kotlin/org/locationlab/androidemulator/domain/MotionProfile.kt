package org.locationlab.androidemulator.domain

import kotlinx.serialization.Serializable

/**
 * The Android body frame has x right, y toward the top edge, and z out of the screen.
 * Vehicle forward is body +Y when flat. Mount pitch rotates about body +X; positive
 * pitch raises the top edge. FLAT is screen-up/on-dash, HANDHELD is held while reading,
 * HANDLEBAR is a bike mount, and POCKET is upright in a trouser pocket with +Y up.
 * Mount attitudes are applied to a flat forward-facing pose.
 */
@Serializable
enum class DeviceMount(val pitchDegrees: Double) {
    FLAT(0.0),
    HANDHELD(45.0),
    HANDLEBAR(60.0),
    POCKET(90.0),
    ;

    fun attitudeInVehicleFrame(): Quaternion =
        Quaternion.fromAxisAngle(Vec3.UNIT_X, Math.toRadians(pitchDegrees))
}

@Serializable
enum class NoiseProfile {
    DETERMINISTIC,
    REALISTIC_NOISE,
}

@Serializable
data class MotionProfileDefaults(
    val defaultMaxSpeed: Speed,
    val maxSupportedSpeed: Speed,
    val longitudinalAccelerationLimitMps2: Double,
    val brakingLimitMps2: Double,
    val lateralAccelerationLimitMps2: Double,
    val jerkLimitMps3: Double,
    val cadenceHz: Double,
    val vibrationBandLowHz: Double,
    val vibrationBandHighHz: Double,
    val vibrationRmsMps2: Double,
    val stationaryVibrationRmsMps2: Double,
    val gyroNoiseRmsRadPerSec: Double,
    val magnetometerNoiseRmsMicrotesla: Double,
    val gpsLateralErrorRmsMeters: Double,
    val gpsLateralErrorBoundMeters: Double,
    val attitudeVariationDegrees: Double,
    val defaultMount: DeviceMount,
    val allowedMounts: Set<DeviceMount>,
    val trafficStopsEnabled: Boolean,
) {
    init {
        listOf(
            longitudinalAccelerationLimitMps2,
            brakingLimitMps2,
            lateralAccelerationLimitMps2,
            jerkLimitMps3,
            cadenceHz,
            vibrationBandLowHz,
            vibrationBandHighHz,
            vibrationRmsMps2,
            stationaryVibrationRmsMps2,
            gyroNoiseRmsRadPerSec,
            magnetometerNoiseRmsMicrotesla,
            gpsLateralErrorRmsMeters,
            gpsLateralErrorBoundMeters,
            attitudeVariationDegrees,
        ).forEach {
            require(it.isFinite() && it >= 0.0)
        }
        require(defaultMaxSpeed.metersPerSecond <= maxSupportedSpeed.metersPerSecond)
        require(vibrationBandLowHz <= vibrationBandHighHz)
        require(defaultMount in allowedMounts)
    }
}

/**
 * Chosen simulation parameters, not empirical measurements.
 */
@Serializable
enum class MotionProfile(val defaults: MotionProfileDefaults) {
    CAR(
        MotionProfileDefaults(
            Speed.fromKilometersPerHour(58.0),
            Speed.fromKilometersPerHour(200.0),
            1.5,
            2.0,
            1.5,
            2.0,
            0.0,
            2.0,
            18.0,
            0.42,
            0.085,
            0.02,
            0.05,
            0.3,
            1.0,
            0.6,
            DeviceMount.FLAT,
            setOf(DeviceMount.FLAT, DeviceMount.HANDHELD),
            true,
        ),
    ),
    BIKE(
        MotionProfileDefaults(
            Speed.fromKilometersPerHour(22.0),
            Speed.fromKilometersPerHour(60.0),
            1.0,
            2.5,
            2.0,
            2.0,
            1.3,
            2.0,
            18.0,
            0.72,
            0.025,
            0.04,
            0.05,
            0.5,
            1.5,
            1.5,
            DeviceMount.HANDLEBAR,
            setOf(DeviceMount.HANDLEBAR, DeviceMount.POCKET, DeviceMount.HANDHELD),
            true,
        ),
    ),
    WALKING(
        MotionProfileDefaults(
            Speed.fromKilometersPerHour(5.0),
            Speed.fromKilometersPerHour(8.0),
            0.5,
            1.0,
            1.0,
            1.0,
            1.8,
            1.5,
            12.0,
            0.40,
            0.025,
            0.08,
            0.1,
            1.0,
            3.0,
            3.0,
            DeviceMount.HANDHELD,
            setOf(DeviceMount.HANDHELD, DeviceMount.POCKET, DeviceMount.FLAT),
            false,
        ),
    ),
    RUNNING(
        MotionProfileDefaults(
            Speed.fromKilometersPerHour(11.0),
            Speed.fromKilometersPerHour(25.0),
            1.0,
            1.5,
            1.5,
            2.0,
            2.7,
            2.0,
            16.0,
            0.85,
            0.025,
            0.15,
            0.1,
            1.0,
            3.0,
            5.0,
            DeviceMount.POCKET,
            setOf(DeviceMount.POCKET, DeviceMount.HANDHELD),
            false,
        ),
    ),
    STATIONARY(
        MotionProfileDefaults(
            Speed.ZERO,
            Speed.ZERO,
            0.0,
            0.0,
            0.0,
            0.0,
            0.0,
            0.0,
            0.0,
            0.0,
            0.025,
            0.002,
            0.05,
            0.3,
            1.0,
            0.0,
            DeviceMount.FLAT,
            DeviceMount.entries.toSet(),
            false,
        ),
    ),
    ;

    val isMoving: Boolean
        get() = this != STATIONARY

    fun validateMaxSpeed(speed: Speed): Speed {
        if (this == STATIONARY) {
            require(speed == Speed.ZERO)
        } else {
            require(speed.metersPerSecond > 0.0)
            require(speed.metersPerSecond <= defaults.maxSupportedSpeed.metersPerSecond)
            require(speed.metersPerSecond <= SpeedLimits.PRODUCT_MAX.metersPerSecond)
        }
        return speed
    }

    fun supports(mount: DeviceMount): Boolean = mount in defaults.allowedMounts
}

@Serializable
data class MotionConfiguration(
    val profile: MotionProfile,
    val mount: DeviceMount = profile.defaults.defaultMount,
    val noise: NoiseProfile = NoiseProfile.DETERMINISTIC,
    val syntheticSensorsEnabled: Boolean = true,
) {
    init {
        require(profile.supports(mount))
    }
}
