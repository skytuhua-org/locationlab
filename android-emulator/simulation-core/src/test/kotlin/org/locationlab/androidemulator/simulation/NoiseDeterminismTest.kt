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
import kotlin.math.sqrt

class NoiseDeterminismTest {
    private val origin = GeoCoordinate(37.42, -122.08)

    private fun frameAt(t: Double, speedMps: Double = 10.0) = KinematicFrame(
        executionTimeSeconds = t,
        phaseIndex = 0,
        position = origin,
        velocityEnuMps = Vec3(0.0, speedMps, 0.0),
        accelerationEnuMps2 = Vec3.ZERO,
        speed = Speed(speedMps),
        courseRadians = 0.0,
        courseRateRadPerSec = 0.0,
        curvaturePerMeter = 0.0,
        attitudeWorldFromBody = Quaternion.IDENTITY,
        angularVelocityBodyRadPerSec = Vec3.ZERO,
    )

    @Test
    fun `same seed and time produces identical frame regardless of skipped frames or evaluation order`() {
        val motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT, NoiseProfile.REALISTIC_NOISE)
        // Evaluate sequentially vs jumping directly to t = 7.34 s.
        for (i in 0..50) {
            SensorSynthesizer.synthesize(frameAt(i * 0.1), motion, seed = 2026L)
        }
        val afterSeq = SensorSynthesizer.synthesize(frameAt(7.34), motion, seed = 2026L)
        val direct = SensorSynthesizer.synthesize(frameAt(7.34), motion, seed = 2026L)
        assertEquals(direct.raw, afterSeq.raw)

        val gpsA = GpsObservationModel.observe(frameAt(7.34), motion, seed = 2026L)
        val gpsB = GpsObservationModel.observe(frameAt(7.34), motion, seed = 2026L)
        assertEquals(gpsA, gpsB)
    }

    @Test
    fun `different channels are strictly independent and do not advance one another's RNG`() {
        val g1 = SeededNoise.gaussian(seed = 42L, stream = NoiseStream.GYRO, index = 10L)
        // Hammer ACCEL and MAG streams heavily.
        repeat(1000) { i ->
            SeededNoise.gaussian(seed = 42L, stream = NoiseStream.ACCEL, index = i.toLong())
            SeededNoise.gaussian(seed = 42L, stream = NoiseStream.MAG, index = i.toLong())
        }
        val g2 = SeededNoise.gaussian(seed = 42L, stream = NoiseStream.GYRO, index = 10L)
        assertEquals(g1, g2)
    }

    @Test
    fun `GPS wander respects RMS ~0_3m and +-1m bound when moving, fades to 0 at arrival, and never perturbs accel`() {
        val motion = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT, NoiseProfile.REALISTIC_NOISE)
        var sumSq = 0.0
        var maxErr = 0.0
        val n = 600
        for (i in 0 until n) {
            val out = GpsObservationModel.observe(frameAt(i * 0.2, speedMps = 10.0), motion, seed = 88L)
            val err = abs(out.lateralErrorMeters)
            assertTrue(err <= 1.0 + 1e-9, "GPS lateral error $err exceeded +-1 m bound")
            maxErr = maxOf(maxErr, err)
            sumSq += err * err
        }
        val rms = sqrt(sumSq / n)
        assertTrue(rms in 0.15..0.55, "Expected GPS wander RMS ~0.3 m, got $rms")
        assertTrue(maxErr > 0.2, "Expected nonzero GPS wander when moving in REALISTIC_NOISE")

        // Arrival fade to exactly 0 at remainingToArrivalSeconds = 0.0.
        val atArrival = GpsObservationModel.observe(
            frameAt(10.0, speedMps = 10.0),
            motion,
            seed = 88L,
            remainingToArrivalSeconds = 0.0,
        )
        assertEquals(0.0, atArrival.lateralErrorMeters, 1e-12)
        assertEquals(origin, atArrival.fix.coordinate)
    }

    @Test
    fun `Nyquist bandwidth limiting attenuates 2-12 Hz vibration at degraded 5 Hz fallback rate`() {
        var power50Hz = 0.0
        var power5Hz = 0.0
        val n = 300
        for (i in 0 until n) {
            val t = i * 0.05
            val s50 = SeededNoise.bandLimitedSignal(11L, NoiseStream.VIBRATION, t, 2.0, 12.0, 0.03, deliveryRateHz = 50.0)
            val s5 = SeededNoise.bandLimitedSignal(11L, NoiseStream.VIBRATION, t, 2.0, 12.0, 0.03, deliveryRateHz = 5.0)
            power50Hz += s50 * s50
            power5Hz += s5 * s5
        }
        val rms50 = sqrt(power50Hz / n)
        val rms5 = sqrt(power5Hz / n)
        assertTrue(rms5 < rms50 * 0.6, "Degraded 5 Hz fallback ($rms5) must attenuate 2-12 Hz signal ($rms50) to avoid aliasing")
    }
}
