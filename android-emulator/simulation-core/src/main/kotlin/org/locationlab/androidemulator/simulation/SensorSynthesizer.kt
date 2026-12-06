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
import kotlin.math.sin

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
    private const val ATTITUDE_DT_SECONDS = 0.01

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

        fun computeAttitudeAt(sampleTime: Double, sampleCourse: Double, sampleBikeLean: Double): Quaternion {
            val qYaw = Quaternion.fromCourseClockwiseFromNorth(sampleCourse)
            val (extraRoll, extraPitch, extraYaw) = modalAttitudeAngles(
                profile = effectiveProfile,
                noise = motion.noise,
                seed = seed,
                timeSeconds = sampleTime,
                speedMps = speed,
                bikeLeanRollRad = sampleBikeLean,
            )
            // Apply yaw perturbation, then roll about vehicle +Y (forward), then pitch about vehicle +X (right),
            // and finally the fixed device mount pitch about body +X.
            val qPerturb = Quaternion.fromAxisAngle(Vec3.UNIT_Z, extraYaw) *
                Quaternion.fromAxisAngle(Vec3.UNIT_Y, extraRoll) *
                Quaternion.fromAxisAngle(Vec3.UNIT_X, extraPitch)
            val qMount = motion.mount.attitudeInVehicleFrame()
            return (qYaw * qPerturb * qMount).normalized()
        }

        val qNowRaw = computeAttitudeAt(t, psi, bikeLeanRad)
        val qNow = if (previousAttitude != null) qNowRaw.alignedWith(previousAttitude) else qNowRaw

        // Compute coherent body angular velocity from the attitude trajectory via shortest-arc quaternion log.
        val qMinus = computeAttitudeAt(
            sampleTime = t - ATTITUDE_DT_SECONDS,
            sampleCourse = psi - psiDot * ATTITUDE_DT_SECONDS,
            sampleBikeLean = bikeLeanRad,
        )
        val qPlus = computeAttitudeAt(
            sampleTime = t + ATTITUDE_DT_SECONDS,
            sampleCourse = psi + psiDot * ATTITUDE_DT_SECONDS,
            sampleBikeLean = bikeLeanRad,
        )
        val omegaPhysicalB = angularVelocityFromQuaternionPair(qMinus, qPlus, 2.0 * ATTITUDE_DT_SECONDS)

        // 2. Transform world acceleration and gravity into body frame:
        //    linear_acceleration_B = R_BW * a_W
        //    gravity_sensor_B      = -R_BW * g_W = R_BW * (0, 0, +g)
        val rBw = qNow.conjugate()
        val linearAccelKinematicB = rBw.rotate(frame.accelerationEnuMps2)
        val gravitySensorB = rBw.rotate(-GRAVITY_WORLD_ENU_MPS2)

        // 3. Add coherent multi-modal kinematic acceleration signatures (pedal cadence, walking gait, running stride)
        //    in vehicle frame, rotated into device body frame via mount inverse.
        val modalAccelVehicle = modalBodyAcceleration(effectiveProfile, t, speed)
        val modalAccelB = motion.mount.attitudeInVehicleFrame().conjugate().rotate(modalAccelVehicle)
        val linearAccelB = linearAccelKinematicB + modalAccelB

        // 4. Add measurement-level vibration and sensor noise when REALISTIC_NOISE is active.
        val defaults = effectiveProfile.defaults
        val (accelNoiseB, gyroNoiseB, magNoiseB) = if (motion.noise == NoiseProfile.REALISTIC_NOISE) {
            val vibRms = if (effectiveProfile == MotionProfile.STATIONARY) {
                defaults.stationaryVibrationRmsMps2
            } else {
                defaults.vibrationRmsMps2
            }
            val vibLow = if (effectiveProfile == MotionProfile.STATIONARY) 1.0 else defaults.vibrationBandLowHz
            val vibHigh = if (effectiveProfile == MotionProfile.STATIONARY) 8.0 else defaults.vibrationBandHighHz

            val aNoise = Vec3(
                SeededNoise.bandLimitedSignal(seed, NoiseStream.VIBRATION, t, vibLow, vibHigh, vibRms * 0.5, deliveryRateHz, 0),
                SeededNoise.bandLimitedSignal(seed, NoiseStream.VIBRATION, t, vibLow, vibHigh, vibRms * 0.5, deliveryRateHz, 1),
                SeededNoise.bandLimitedSignal(seed, NoiseStream.VIBRATION, t, vibLow, vibHigh, vibRms, deliveryRateHz, 2),
            )
            val gNoise = Vec3(
                SeededNoise.gridMeasurementNoise(seed, NoiseStream.GYRO, t, defaults.gyroNoiseRmsRadPerSec, deliveryRateHz, 0),
                SeededNoise.gridMeasurementNoise(seed, NoiseStream.GYRO, t, defaults.gyroNoiseRmsRadPerSec, deliveryRateHz, 1),
                SeededNoise.gridMeasurementNoise(seed, NoiseStream.GYRO, t, defaults.gyroNoiseRmsRadPerSec, deliveryRateHz, 2),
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
    ): Triple<Double, Double, Double> {
        var roll = bikeLeanRollRad
        var pitch = 0.0
        var yaw = 0.0

        when (profile) {
            MotionProfile.BIKE -> {
                val cadenceHz = bikeCadenceHz(speedMps)
                val phase = 2.0 * PI * cadenceHz * timeSeconds
                // Subtle pedal-stroke handlebar/frame roll sway (~1.5 deg).
                roll += Math.toRadians(1.5) * sin(phase)
            }

            MotionProfile.WALKING -> {
                val stepHz = walkingCadenceHz(speedMps)
                val stridePhase = PI * stepHz * timeSeconds // Half step freq = full left-right cycle
                // Mediolateral roll sway and subtle yaw cadence during walking.
                roll += Math.toRadians(2.0) * sin(stridePhase)
                pitch += Math.toRadians(1.2) * sin(2.0 * stridePhase)
                yaw += Math.toRadians(1.5) * cos(stridePhase)
            }

            MotionProfile.RUNNING -> {
                val stepHz = runningCadenceHz(speedMps)
                val stridePhase = PI * stepHz * timeSeconds
                // Stronger torso pitch and roll oscillation during running.
                roll += Math.toRadians(4.0) * sin(stridePhase)
                pitch += Math.toRadians(3.5) * sin(2.0 * stridePhase)
                yaw += Math.toRadians(2.5) * cos(stridePhase)
            }

            MotionProfile.CAR, MotionProfile.STATIONARY -> {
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
     * Deterministic periodic linear acceleration signature in the vehicle frame (+X right, +Y forward, +Z up)
     * for non-car active motion modes.
     */
    private fun modalBodyAcceleration(
        profile: MotionProfile,
        timeSeconds: Double,
        speedMps: Double,
    ): Vec3 {
        if (speedMps <= 1e-4) return Vec3.ZERO
        return when (profile) {
            MotionProfile.BIKE -> {
                val cadenceHz = bikeCadenceHz(speedMps)
                val phase = 2.0 * PI * cadenceHz * timeSeconds
                // ~1.4 Hz pedal-cadence vertical & lateral oscillation.
                val ax = 0.25 * sin(phase)
                val ay = 0.15 * sin(2.0 * phase)
                val az = 0.35 * sin(2.0 * phase)
                Vec3(ax, ay, az)
            }

            MotionProfile.WALKING -> {
                val stepHz = walkingCadenceHz(speedMps)
                val stepPhase = 2.0 * PI * stepHz * timeSeconds
                val stridePhase = 0.5 * stepPhase
                // Bipedal gait: vertical heel-strike/bounce, fore-aft propulsion/braking, mediolateral sway.
                val ax = 0.65 * sin(stridePhase)
                val ay = 0.85 * sin(stepPhase - 0.4)
                val az = 1.60 * sin(stepPhase) + 0.45 * sin(2.0 * stepPhase)
                Vec3(ax, ay, az)
            }

            MotionProfile.RUNNING -> {
                val stepHz = runningCadenceHz(speedMps)
                val stepPhase = 2.0 * PI * stepHz * timeSeconds
                val stridePhase = 0.5 * stepPhase
                // High-impact running stride cycle: strong vertical & fore-aft impulse.
                val ax = 1.20 * sin(stridePhase)
                val ay = 2.10 * sin(stepPhase - 0.35)
                val az = 4.50 * sin(stepPhase) + 1.40 * sin(2.0 * stepPhase)
                Vec3(ax, ay, az)
            }

            MotionProfile.CAR, MotionProfile.STATIONARY -> Vec3.ZERO
        }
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
