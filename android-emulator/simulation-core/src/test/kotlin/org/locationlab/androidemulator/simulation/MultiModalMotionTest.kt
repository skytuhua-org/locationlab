package org.locationlab.androidemulator.simulation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.DeviceMount
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.KinematicFrame
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.NoiseProfile
import org.locationlab.androidemulator.domain.Quaternion
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.Vec3
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sqrt

class MultiModalMotionTest {
    private val origin = GeoCoordinate(37.42, -122.08)
    private val g = SensorSynthesizer.GRAVITY_MPS2

    private fun movingFrame(
        t: Double,
        speedMps: Double,
        accelW: Vec3 = Vec3.ZERO,
        courseRate: Double = 0.0,
    ): KinematicFrame = KinematicFrame(
        executionTimeSeconds = t,
        phaseIndex = 0,
        position = origin,
        velocityEnuMps = Vec3(0.0, speedMps, 0.0),
        accelerationEnuMps2 = accelW,
        speed = Speed(speedMps),
        courseRadians = 0.0,
        courseRateRadPerSec = courseRate,
        curvaturePerMeter = if (speedMps > 1e-6) courseRate / speedMps else 0.0,
        attitudeWorldFromBody = Quaternion.IDENTITY,
        angularVelocityBodyRadPerSec = Vec3(0.0, 0.0, -courseRate),
    )

    @Test
    fun `CAR realistic noise adds band-limited road vibration when moving and subtle engine-idle vibration when stopped`() {
        val carNoisy = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT, NoiseProfile.REALISTIC_NOISE)
        var movingSumSq = 0.0
        var stoppedSumSq = 0.0
        val n = 400
        for (i in 0 until n) {
            val t = i * 0.02
            val moving = SensorSynthesizer.synthesize(movingFrame(t, speedMps = 12.0), carNoisy, seed = 7L)
            val dzMove = moving.raw.accelerometerMps2.z - g
            movingSumSq += dzMove * dzMove

            val stopped = SensorSynthesizer.synthesize(movingFrame(t, speedMps = 0.0), carNoisy, seed = 7L)
            val dzStop = stopped.raw.accelerometerMps2.z - g
            stoppedSumSq += dzStop * dzStop
        }
        val movingRms = sqrt(movingSumSq / n)
        val stoppedRms = sqrt(stoppedSumSq / n)
        assertTrue(movingRms in 0.25..0.65, "Expected moving car vibration RMS in 0.25..0.65, got $movingRms")
        assertTrue(stoppedRms in 0.06..0.12, "Expected stopped CAR engine-idle vibration RMS in 0.06..0.12, got $stoppedRms")
    }

    @Test
    fun `BIKE applies banking lean atan(v psi_dot over g) coherently across attitude, gravity, magnetometer, and pedal cadence`() {
        val bike = MotionConfiguration(MotionProfile.BIKE, DeviceMount.HANDLEBAR, NoiseProfile.DETERMINISTIC)
        val v = 6.0
        val psiDot = 0.3 // right turn, a_lat = 1.8 m/s^2
        val expectedLean = atan((v * psiDot) / g)
        val straight = SensorSynthesizer.synthesize(movingFrame(0.0, speedMps = v), bike, seed = 1L)
        val turning = SensorSynthesizer.synthesize(
            movingFrame(0.0, speedMps = v, accelW = Vec3(v * psiDot, 0.0, 0.0), courseRate = psiDot),
            bike,
            seed = 1L,
        )

        assertEquals(expectedLean, turning.bikeLeanRollRadians, 1e-9)
        // Attitude, gravity projection, and magnetometer all reflect the banking roll coherently.
        assertTrue(turning.attitudeWorldFromBody.angleTo(straight.attitudeWorldFromBody) > expectedLean * 0.9)
        assertTrue(abs(turning.modeled.gravityMps2.x - straight.modeled.gravityMps2.x) > 1.0)
        assertTrue(abs(turning.raw.magneticFieldMicrotesla.x - straight.raw.magneticFieldMicrotesla.x) > 3.0)
        // Pedal cadence ~1.4 Hz produces periodic vertical/lateral oscillation.
        val cadence = SensorSynthesizer.bikeCadenceHz(v)
        assertTrue(cadence in 1.25..1.55)
    }

    @Test
    fun `WALKING and RUNNING produce distinct speed-scaled gait and stride signatures with coherent gyro`() {
        val walkCfg = MotionConfiguration(MotionProfile.WALKING, DeviceMount.HANDHELD, NoiseProfile.DETERMINISTIC)
        val runCfg = MotionConfiguration(MotionProfile.RUNNING, DeviceMount.POCKET, NoiseProfile.DETERMINISTIC)

        val walkSpeed = MotionProfile.WALKING.defaults.defaultMaxSpeed.metersPerSecond
        val runSpeed = MotionProfile.RUNNING.defaults.defaultMaxSpeed.metersPerSecond
        assertTrue(SensorSynthesizer.walkingCadenceHz(walkSpeed) in 1.8..2.0)
        assertTrue(SensorSynthesizer.runningCadenceHz(runSpeed) in 2.7..3.0)

        var walkPeakLinear = 0.0
        var runPeakLinear = 0.0
        var walkPeakGyro = 0.0
        var runPeakGyro = 0.0
        for (i in 0..100) {
            val t = i * 0.02
            val w = SensorSynthesizer.synthesize(movingFrame(t, speedMps = walkSpeed), walkCfg)
            val r = SensorSynthesizer.synthesize(movingFrame(t, speedMps = runSpeed), runCfg)
            walkPeakLinear = maxOf(walkPeakLinear, w.modeled.linearAccelerationMps2.norm)
            runPeakLinear = maxOf(runPeakLinear, r.modeled.linearAccelerationMps2.norm)
            walkPeakGyro = maxOf(walkPeakGyro, w.raw.gyroscopeRadPerSec.norm)
            runPeakGyro = maxOf(runPeakGyro, r.raw.gyroscopeRadPerSec.norm)
        }

        assertTrue(walkPeakLinear > 1.0, "Walking should exhibit clear gait acceleration, got $walkPeakLinear")
        assertTrue(runPeakLinear > walkPeakLinear * 2.0, "Running stride impact ($runPeakLinear) must exceed walking ($walkPeakLinear)")
        assertTrue(walkPeakGyro > 0.05 && runPeakGyro > walkPeakGyro, "Running gyro ($runPeakGyro) must exceed walking ($walkPeakGyro)")
    }
}
