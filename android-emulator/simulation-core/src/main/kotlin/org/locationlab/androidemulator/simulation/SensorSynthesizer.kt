package org.locationlab.androidemulator.simulation

import org.locationlab.androidemulator.domain.DeviceMount
import org.locationlab.androidemulator.domain.KinematicFrame
import org.locationlab.androidemulator.domain.ModeledVirtualSensors
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.NoiseProfile
import org.locationlab.androidemulator.domain.Quaternion
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.UnitConversions
import org.locationlab.androidemulator.domain.Vec3
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

data class SynthesizedSensors(
    val raw: RawSensorFrame,
    val modeled: ModeledVirtualSensors,
    val effectiveProfile: MotionProfile,
    val attitudeWorldFromBody: Quaternion,
    val bikeLeanRollRadians: Double = 0.0,
)

/**
 * Coherent ENU -> Android device-frame (B: +X right, +Y forward, +Z out of screen) sensor
 * synthesizer. Supports multi-modal motion signatures (CAR, BIKE, WALKING, RUNNING, STATIONARY),
 * device mounts (FLAT, HANDHELD, HANDLEBAR, POCKET), and DETERMINISTIC vs REALISTIC_NOISE.
 */
object SensorSynthesizer {
    const val GRAVITY_MPS2 = UnitConversions.STANDARD_GRAVITY_MPS2

    /**
     * World magnetic field in ENU (microtesla): 50 µT magnitude, 0° declination, 60° downward inclination.
     * North component = 50 * cos(60°) = +25 µT; Up component = -50 * sin(60°) = -43.30127018922193 µT.
     */
    val DEFAULT_MAGNETIC_FIELD_ENU_UT = Vec3(0.0, 25.0, -43.30127018922193)
    val GRAVITY_WORLD_ENU_MPS2 = Vec3(0.0, 0.0, -GRAVITY_MPS2)

    private const val MAX_BIKE_LEAN_RADIANS = 0.7853981633974483 // 45 deg
    private const val CAR_BODY_ROLL_RAD_PER_G = 0.06
    private const val MAX_CAR_LAT_G = 0.8
    private const val ATTITUDE_DT_SECONDS = 0.002

    fun synthesize(
        frame: KinematicFrame,
        motion: MotionConfiguration,
        seed: Long = 0L,
        deliveryRateHz: Double = SeededNoise.DEFAULT_DELIVERY_RATE_HZ,
        previousAttitude: Quaternion? = null,
        magneticFieldEnuMicrotesla: Vec3 = DEFAULT_MAGNETIC_FIELD_ENU_UT,
    ): SynthesizedSensors {
        val effectiveProfile = if (frame.isStationary) MotionProfile.STATIONARY else motion.profile
        val t = frame.executionTimeSeconds
        val speed = frame.speed.metersPerSecond
        val psi = frame.courseRadians
        val psiDot = frame.courseRateRadPerSec

        // 1. Compute physical attitude (yaw + multi-modal pitch/roll + slow attitude variation + mount)
        //    and its exact analytical/central-difference body angular velocity so gyro, gravity,
        //    and magnetometer are 100% mutually coherent.
        val bikeLeanRad = if (effectiveProfile == MotionProfile.BIKE) {
            atan((speed * psiDot) / GRAVITY_MPS2).coerceIn(-MAX_BIKE_LEAN_RADIANS, MAX_BIKE_LEAN_RADIANS)
        } else {
            0.0
        }
        val carBodyRollRad = if (effectiveProfile == MotionProfile.CAR) {
            val lateralG = ((speed * psiDot) / GRAVITY_MPS2).coerceIn(-MAX_CAR_LAT_G, MAX_CAR_LAT_G)
            -CAR_BODY_ROLL_RAD_PER_G * lateralG
        } else {
            0.0
        }

        fun computeAttitudeAt(
            sampleTime: Double,
            sampleCourse: Double,
            sampleBikeLean: Double,
            sampleCarBodyRoll: Double,
        ): Quaternion {
            val qYaw = Quaternion.fromCourseClockwiseFromNorth(sampleCourse)
            val (extraRoll, extraPitch, extraYaw) = modalAttitudeAngles(
                profile = effectiveProfile,
                noise = motion.noise,
                seed = seed,
                timeSeconds = sampleTime,
                speedMps = speed,
                bikeLeanRollRad = sampleBikeLean,
                carBodyRollRad = sampleCarBodyRoll,
            )
            // Apply yaw perturbation, then roll about vehicle +Y (forward), then pitch about vehicle +X (right),
            // and finally the fixed device mount pitch about body +X.
            val qPerturb = Quaternion.fromAxisAngle(Vec3.UNIT_Z, extraYaw) *
                Quaternion.fromAxisAngle(Vec3.UNIT_Y, extraRoll) *
                Quaternion.fromAxisAngle(Vec3.UNIT_X, extraPitch)
            val qMount = motion.mount.attitudeInVehicleFrame()
            return (qYaw * qPerturb * qMount).normalized()
        }

        val qNowRaw = computeAttitudeAt(t, psi, bikeLeanRad, carBodyRollRad)
        val qNow = if (previousAttitude != null) qNowRaw.alignedWith(previousAttitude) else qNowRaw

        // Compute coherent body angular velocity from the attitude trajectory via shortest-arc quaternion log.
        val qMinus = computeAttitudeAt(
            sampleTime = t - ATTITUDE_DT_SECONDS,
            sampleCourse = psi - psiDot * ATTITUDE_DT_SECONDS,
            sampleBikeLean = bikeLeanRad,
            sampleCarBodyRoll = carBodyRollRad,
        )
        val qPlus = computeAttitudeAt(
            sampleTime = t + ATTITUDE_DT_SECONDS,
            sampleCourse = psi + psiDot * ATTITUDE_DT_SECONDS,
            sampleBikeLean = bikeLeanRad,
            sampleCarBodyRoll = carBodyRollRad,
        )
        val omegaPhysicalB = angularVelocityFromQuaternionPair(qMinus, qPlus, 2.0 * ATTITUDE_DT_SECONDS)

        // 2. Transform world acceleration and gravity into body frame:
        //    linear_acceleration_B = R_BW * a_W
        //    gravity_sensor_B      = -R_BW * g_W = R_BW * (0, 0, +g)
        val rBw = qNow.conjugate()
        val linearAccelKinematicB = rBw.rotate(frame.accelerationEnuMps2)
        val gravitySensorB = rBw.rotate(-GRAVITY_WORLD_ENU_MPS2)

        // 3. Add coherent multi-modal kinematic acceleration signatures (car suspension heave,
        //    bike pedal cadence, walking gait, running stride) in vehicle frame, rotated into
        //    device body frame via mount inverse.
        val modalAccelVehicle = modalBodyAcceleration(
            profile = effectiveProfile,
            noise = motion.noise,
            seed = seed,
            timeSeconds = t,
            speedMps = speed,
        )
        val modalAccelB = motion.mount.attitudeInVehicleFrame().conjugate().rotate(modalAccelVehicle)
        val linearAccelB = linearAccelKinematicB + modalAccelB

        // 4. Add measurement-level vibration and sensor noise when REALISTIC_NOISE is active.
        val defaults = effectiveProfile.defaults
        val (accelNoiseB, gyroNoiseB, magNoiseB) = if (motion.noise == NoiseProfile.REALISTIC_NOISE) {
            val isCarEngineIdle = effectiveProfile == MotionProfile.STATIONARY && motion.profile == MotionProfile.CAR
            val vibRms = when {
                isCarEngineIdle -> MotionProfile.CAR.defaults.stationaryVibrationRmsMps2
                effectiveProfile == MotionProfile.STATIONARY -> defaults.stationaryVibrationRmsMps2
                effectiveProfile == MotionProfile.CAR -> {
                    val speedFactor = (speed / defaults.defaultMaxSpeed.metersPerSecond).coerceIn(0.0, 1.5)
                    defaults.vibrationRmsMps2 * (0.35 + 0.65 * sqrt(speedFactor))
                }
                effectiveProfile == MotionProfile.BIKE -> {
                    val speedFactor = (speed / defaults.defaultMaxSpeed.metersPerSecond).coerceIn(0.0, 1.5)
                    defaults.vibrationRmsMps2 * (0.30 + 0.70 * sqrt(speedFactor))
                }
                else -> defaults.vibrationRmsMps2
            }
            val vibLow = when {
                isCarEngineIdle -> 8.0
                effectiveProfile == MotionProfile.STATIONARY -> 1.0
                else -> defaults.vibrationBandLowHz
            }
            val vibHigh = when {
                isCarEngineIdle -> 20.0
                effectiveProfile == MotionProfile.STATIONARY -> 12.0
                else -> defaults.vibrationBandHighHz
            }
            val gyroRms = if (isCarEngineIdle) 0.008 else defaults.gyroNoiseRmsRadPerSec

            val aNoise = Vec3(
                SeededNoise.bandLimitedSignal(seed, NoiseStream.VIBRATION, t, vibLow, vibHigh, vibRms * 0.55, deliveryRateHz, 0),
                SeededNoise.bandLimitedSignal(seed, NoiseStream.VIBRATION, t, vibLow, vibHigh, vibRms * 0.55, deliveryRateHz, 1),
                SeededNoise.bandLimitedSignal(seed, NoiseStream.VIBRATION, t, vibLow, vibHigh, vibRms, deliveryRateHz, 2),
            )
            val gNoise = Vec3(
                SeededNoise.gridMeasurementNoise(seed, NoiseStream.GYRO, t, gyroRms, deliveryRateHz, 0),
                SeededNoise.gridMeasurementNoise(seed, NoiseStream.GYRO, t, gyroRms, deliveryRateHz, 1),
                SeededNoise.gridMeasurementNoise(seed, NoiseStream.GYRO, t, gyroRms, deliveryRateHz, 2),
            )
            val mNoise = Vec3(
                SeededNoise.gridMeasurementNoise(seed, NoiseStream.MAG, t, defaults.magnetometerNoiseRmsMicrotesla, deliveryRateHz, 0),
                SeededNoise.gridMeasurementNoise(seed, NoiseStream.MAG, t, defaults.magnetometerNoiseRmsMicrotesla, deliveryRateHz, 1),
                SeededNoise.gridMeasurementNoise(seed, NoiseStream.MAG, t, defaults.magnetometerNoiseRmsMicrotesla, deliveryRateHz, 2),
            )
            Triple(aNoise, gNoise, mNoise)
        } else {
            Triple(Vec3.ZERO, Vec3.ZERO, Vec3.ZERO)
        }

        val accelerometerB = linearAccelB + gravitySensorB + accelNoiseB
        val gyroscopeB = omegaPhysicalB + gyroNoiseB
        val magnetometerB = rBw.rotate(magneticFieldEnuMicrotesla) + magNoiseB

        return SynthesizedSensors(
            raw = RawSensorFrame(
                accelerometerMps2 = accelerometerB,
                gyroscopeRadPerSec = gyroscopeB,
                magneticFieldMicrotesla = magnetometerB,
            ),
            modeled = ModeledVirtualSensors(
                gravityMps2 = gravitySensorB,
                linearAccelerationMps2 = linearAccelB,
                rotationVector = qNow,
            ),
            effectiveProfile = effectiveProfile,
            attitudeWorldFromBody = qNow,
            bikeLeanRollRadians = bikeLeanRad,
        )
    }

    /**
     * Returns (rollRad, pitchRad, yawRad) perturbations in the vehicle frame.
     * Because these are applied directly to the attitude quaternion, their effects appear
     * coherently across gravity projection, gyroscope angular rate, and magnetometer.
     */
    private fun modalAttitudeAngles(
        profile: MotionProfile,
        noise: NoiseProfile,
        seed: Long,
        timeSeconds: Double,
        speedMps: Double,
        bikeLeanRollRad: Double,
        carBodyRollRad: Double,
    ): Triple<Double, Double, Double> {
        var roll = bikeLeanRollRad + carBodyRollRad
        var pitch = 0.0
        var yaw = 0.0

        when (profile) {
            MotionProfile.CAR -> {
                if (speedMps > 1e-4) {
                    val heaveHz = carSuspensionHeaveHz(speedMps)
                    val speedScale = carSpeedScale(speedMps)
                    pitch += Math.toRadians(0.22) * sin(2.0 * PI * heaveHz * timeSeconds + 0.4) * speedScale
                    roll += Math.toRadians(0.18) * sin(2.0 * PI * heaveHz * 0.85 * timeSeconds + 1.1) * speedScale
                }
            }

            MotionProfile.BIKE -> {
                val cadenceHz = bikeCadenceHz(speedMps)
                val phase = 2.0 * PI * cadenceHz * timeSeconds
                // Pedal-stroke frame roll sway (~1.6 deg) plus handlebar micro-steering corrections.
                roll += Math.toRadians(1.6) * sin(phase)
                yaw += Math.toRadians(0.75) * sin(2.0 * PI * 1.15 * timeSeconds) +
                    Math.toRadians(0.35) * sin(2.0 * PI * 2.35 * timeSeconds)
                if (noise == NoiseProfile.REALISTIC_NOISE) {
                    yaw += SeededNoise.smoothColoredNoise(
                        seed, NoiseStream.ATTITUDE, timeSeconds, 0.7, Math.toRadians(0.8), Math.toRadians(2.2), 2,
                    )
                }
            }

            MotionProfile.WALKING -> {
                val stepHz = walkingCadenceHz(speedMps)
                val stepPhase = modulatedStepPhase(profile, noise, seed, timeSeconds, stepHz)
                val stridePhase = 0.5 * stepPhase
                val amp = strideAmplitudeScale(profile, noise, seed, timeSeconds) * walkingSpeedScale(speedMps)
                // Handheld/pocket walking torso and arm swing producing ~0.6-1.6 rad/s peak gyro rates.
                roll += (Math.toRadians(5.0) * sin(stridePhase) + Math.toRadians(1.5) * sin(2.0 * stridePhase + 0.5)) * amp
                pitch += (Math.toRadians(3.5) * sin(stepPhase - 0.3) + Math.toRadians(1.2) * sin(2.0 * stepPhase)) * amp
                yaw += Math.toRadians(4.5) * cos(stridePhase) * amp
            }

            MotionProfile.RUNNING -> {
                val stepHz = runningCadenceHz(speedMps)
                val stepPhase = modulatedStepPhase(profile, noise, seed, timeSeconds, stepHz)
                val stridePhase = 0.5 * stepPhase
                val amp = strideAmplitudeScale(profile, noise, seed, timeSeconds) * runningSpeedScale(speedMps)
                // High-energy cyclic pitch/roll/yaw torso and thigh swing (~2.0-4.2 rad/s peak gyro rates).
                roll += (Math.toRadians(10.0) * sin(stridePhase) + Math.toRadians(2.5) * sin(2.0 * stridePhase + 0.4)) * amp
                pitch += (Math.toRadians(6.5) * sin(stepPhase - 0.25) + Math.toRadians(2.0) * sin(2.0 * stepPhase)) * amp
                yaw += Math.toRadians(8.0) * cos(stridePhase) * amp
            }

            MotionProfile.STATIONARY -> {
                // No inherent periodic attitude oscillation.
            }
        }

        // Slow seeded attitude variation when REALISTIC_NOISE is enabled for moving CAR.
        if (noise == NoiseProfile.REALISTIC_NOISE && profile == MotionProfile.CAR) {
            val maxRad = Math.toRadians(profile.defaults.attitudeVariationDegrees)
            roll += SeededNoise.smoothColoredNoise(seed, NoiseStream.ATTITUDE, timeSeconds, 4.0, maxRad * 0.5, maxRad, 0)
            pitch += SeededNoise.smoothColoredNoise(seed, NoiseStream.ATTITUDE, timeSeconds, 4.0, maxRad * 0.5, maxRad, 1)
        }

        return Triple(roll, pitch, yaw)
    }

    /**
     * Multi-modal linear acceleration signature in the vehicle frame (+X right, +Y forward, +Z up).
     * Deterministic for a given (seed, timeSeconds) in both DETERMINISTIC and REALISTIC_NOISE modes.
     */
    private fun modalBodyAcceleration(
        profile: MotionProfile,
        noise: NoiseProfile,
        seed: Long,
        timeSeconds: Double,
        speedMps: Double,
    ): Vec3 {
        if (speedMps <= 1e-4) return Vec3.ZERO
        return when (profile) {
            MotionProfile.CAR -> {
                val heaveHz = carSuspensionHeaveHz(speedMps)
                val speedScale = carSpeedScale(speedMps)
                // Vehicle suspension heave (~1.2-1.8 Hz) with mild lateral/longitudinal chassis coupling.
                val ax = 0.08 * sin(2.0 * PI * heaveHz * 0.85 * timeSeconds + 1.1) * speedScale
                val ay = 0.07 * sin(2.0 * PI * heaveHz * 1.15 * timeSeconds + 2.0) * speedScale
                val az = (0.28 * sin(2.0 * PI * heaveHz * timeSeconds) +
                    0.10 * sin(2.0 * PI * heaveHz * 1.63 * timeSeconds + 0.7)) * speedScale
                Vec3(ax, ay, az)
            }

            MotionProfile.BIKE -> {
                val cadenceHz = bikeCadenceHz(speedMps)
                val phase = 2.0 * PI * cadenceHz * timeSeconds
                val speedScale = (speedMps / MotionProfile.BIKE.defaults.defaultMaxSpeed.metersPerSecond).coerceIn(0.35, 1.35)
                // ~1.25-1.55 Hz pedal-cadence vertical, lateral, and torque oscillation.
                val ax = 0.40 * sin(phase + 0.4) * speedScale
                val ay = 0.25 * sin(2.0 * phase) * speedScale
                val az = (0.55 * sin(phase) + 0.45 * sin(2.0 * phase - 0.3)) * speedScale
                Vec3(ax, ay, az)
            }

            MotionProfile.WALKING -> {
                val stepHz = walkingCadenceHz(speedMps)
                val stepPhase = modulatedStepPhase(profile, noise, seed, timeSeconds, stepHz)
                val stridePhase = 0.5 * stepPhase
                val u = wrapUnit(stepPhase / (2.0 * PI))
                val amp = strideAmplitudeScale(profile, noise, seed, timeSeconds) * walkingSpeedScale(speedMps)
                // Asymmetric bipedal gait: sharp heel-strike impulse, toe-off push, swing-phase dip.
                val ax = (0.95 * sin(stridePhase) + 0.30 * sin(3.0 * stridePhase + 0.4)) * amp
                val ay = (-1.45 * wrappedGaussian(u, 0.10, 0.09) +
                    1.15 * wrappedGaussian(u, 0.48, 0.15) +
                    0.35 * sin(stepPhase - 0.6) - 0.0745) * amp
                val az = (3.60 * wrappedGaussian(u, 0.12, 0.075) +
                    1.10 * wrappedGaussian(u, 0.40, 0.16) -
                    2.20 * wrappedGaussian(u, 0.78, 0.18) - 0.089) * amp
                Vec3(ax, ay, az)
            }

            MotionProfile.RUNNING -> {
                val stepHz = runningCadenceHz(speedMps)
                val stepPhase = modulatedStepPhase(profile, noise, seed, timeSeconds, stepHz)
                val stridePhase = 0.5 * stepPhase
                val u = wrapUnit(stepPhase / (2.0 * PI))
                val amp = strideAmplitudeScale(profile, noise, seed, timeSeconds) * runningSpeedScale(speedMps)
                // High-impact running stride: sharp landing spike (~18-26 m/s^2 total) and airborne flight-phase drop (~2.5-5 m/s^2).
                val ax = (1.60 * sin(stridePhase) * (0.4 + 0.6 * wrappedGaussian(u, 0.18, 0.16))) * amp
                val ay = (-4.00 * wrappedGaussian(u, 0.12, 0.075) +
                    3.50 * wrappedGaussian(u, 0.32, 0.095) - 0.058) * amp
                val az = (13.20 * wrappedGaussian(u, 0.14, 0.075) +
                    4.00 * wrappedGaussian(u, 0.30, 0.09) -
                    6.20 * wrappedGaussian(u, 0.68, 0.25) + 0.341) * amp
                Vec3(ax, ay, az)
            }

            MotionProfile.STATIONARY -> Vec3.ZERO
        }
    }

    private fun modulatedStepPhase(
        profile: MotionProfile,
        noise: NoiseProfile,
        seed: Long,
        timeSeconds: Double,
        stepHz: Double,
    ): Double {
        val base = 2.0 * PI * stepHz * timeSeconds
        if (noise != NoiseProfile.REALISTIC_NOISE) return base
        val phaseJitter = when (profile) {
            MotionProfile.WALKING -> SeededNoise.smoothColoredNoise(seed, NoiseStream.ACCEL, timeSeconds, 1.6, 0.18, 0.45, 10)
            MotionProfile.RUNNING -> SeededNoise.smoothColoredNoise(seed, NoiseStream.ACCEL, timeSeconds, 1.2, 0.16, 0.40, 10)
            else -> 0.0
        }
        return base + phaseJitter
    }

    private fun strideAmplitudeScale(
        profile: MotionProfile,
        noise: NoiseProfile,
        seed: Long,
        timeSeconds: Double,
    ): Double {
        if (noise != NoiseProfile.REALISTIC_NOISE) return 1.0
        val mod = when (profile) {
            MotionProfile.WALKING -> SeededNoise.smoothColoredNoise(seed, NoiseStream.ACCEL, timeSeconds, 0.85, 0.08, 0.20, 11)
            MotionProfile.RUNNING -> SeededNoise.smoothColoredNoise(seed, NoiseStream.ACCEL, timeSeconds, 0.65, 0.09, 0.22, 11)
            else -> 0.0
        }
        return 1.0 + mod
    }

    private fun carSpeedScale(speedMps: Double): Double =
        sqrt((speedMps / MotionProfile.CAR.defaults.defaultMaxSpeed.metersPerSecond).coerceIn(0.0, 1.5))

    private fun walkingSpeedScale(speedMps: Double): Double =
        (speedMps / MotionProfile.WALKING.defaults.defaultMaxSpeed.metersPerSecond).coerceIn(0.35, 1.35)

    private fun runningSpeedScale(speedMps: Double): Double =
        (speedMps / MotionProfile.RUNNING.defaults.defaultMaxSpeed.metersPerSecond).coerceIn(0.45, 1.35)

    private fun wrapUnit(x: Double): Double = ((x % 1.0) + 1.0) % 1.0

    private fun wrappedGaussian(phase01: Double, center: Double, width: Double): Double {
        val d = wrapUnit(phase01 - center + 0.5) - 0.5
        val z = d / width
        return exp(-z * z)
    }

    fun carSuspensionHeaveHz(speedMps: Double): Double {
        val ratio = (speedMps / MotionProfile.CAR.defaults.defaultMaxSpeed.metersPerSecond).coerceIn(0.2, 1.5)
        return (1.35 + 0.25 * ratio).coerceIn(1.2, 1.8)
    }

    fun bikeCadenceHz(speedMps: Double): Double {
        val ratio = (speedMps / MotionProfile.BIKE.defaults.defaultMaxSpeed.metersPerSecond).coerceIn(0.3, 1.5)
        return (1.25 + 0.15 * ratio).coerceIn(1.25, 1.55)
    }

    fun walkingCadenceHz(speedMps: Double): Double {
        val ratio = (speedMps / MotionProfile.WALKING.defaults.defaultMaxSpeed.metersPerSecond).coerceIn(0.5, 1.4)
        return (1.6 + 0.3 * ratio).coerceIn(1.75, 2.05)
    }

    fun runningCadenceHz(speedMps: Double): Double {
        val ratio = (speedMps / MotionProfile.RUNNING.defaults.defaultMaxSpeed.metersPerSecond).coerceIn(0.6, 1.5)
        return (2.5 + 0.35 * ratio).coerceIn(2.65, 3.05)
    }

    private fun angularVelocityFromQuaternionPair(q0: Quaternion, q1: Quaternion, dt: Double): Vec3 {
        val alignedQ1 = q1.alignedWith(q0)
        // q_delta = q0^-1 * q1 represents body-frame rotation over dt.
        val qDelta = (q0.conjugate() * alignedQ1).normalized()
        val vecNorm = kotlin.math.sqrt(qDelta.x * qDelta.x + qDelta.y * qDelta.y + qDelta.z * qDelta.z)
        if (vecNorm < 1e-12) return Vec3.ZERO
        val angle = 2.0 * kotlin.math.atan2(vecNorm, qDelta.w)
        val scale = angle / (vecNorm * dt)
        return Vec3(qDelta.x * scale, qDelta.y * scale, qDelta.z * scale)
    }
}
