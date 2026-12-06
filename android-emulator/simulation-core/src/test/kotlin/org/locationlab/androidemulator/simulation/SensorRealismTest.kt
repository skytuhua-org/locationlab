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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

class SensorRealismTest {
    private val origin = GeoCoordinate(37.42, -122.08)
    private val g = SensorSynthesizer.GRAVITY_MPS2
    private val sampleRateHz = 50.0
    private val dt = 1.0 / sampleRateHz

    private fun frameAt(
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

    private fun collectSeries(
        motion: MotionConfiguration,
        speedMps: Double,
        durationSeconds: Double = 10.0,
        seed: Long = 42L,
    ): List<SynthesizedSensors> {
        val n = (durationSeconds * sampleRateHz).toInt()
        val out = ArrayList<SynthesizedSensors>(n)
        var prevQ: Quaternion? = null
        for (i in 0 until n) {
            val t = i * dt
            val s = SensorSynthesizer.synthesize(
                frame = frameAt(t, speedMps),
                motion = motion,
                seed = seed,
                deliveryRateHz = sampleRateHz,
                previousAttitude = prevQ,
            )
            prevQ = s.attitudeWorldFromBody
            out.add(s)
        }
        return out
    }

    /** Computes dominant frequency (Hz) of a real signal over [minHz, maxHz] via exact DFT. */
    private fun dominantFrequencyHz(
        signal: DoubleArray,
        minHz: Double,
        maxHz: Double,
        stepHz: Double = 0.02,
    ): Double {
        val mean = signal.average()
        var bestFreq = minHz
        var bestMag = -1.0
        var f = minHz
        while (f <= maxHz + 1e-9) {
            var re = 0.0
            var im = 0.0
            val omega = 2.0 * PI * f * dt
            for (i in signal.indices) {
                val x = signal[i] - mean
                val angle = omega * i
                re += x * cos(angle)
                im -= x * sin(angle)
            }
            val mag = hypot(re, im)
            if (mag > bestMag) {
                bestMag = mag
                bestFreq = f
            }
            f += stepHz
        }
        return bestFreq
    }

    private fun gravityRemovedRms(samples: List<SynthesizedSensors>): Double {
        var sumSq = 0.0
        for (s in samples) {
            val diff = s.raw.accelerometerMps2 - s.modeled.gravityMps2
            sumSq += diff.x * diff.x + diff.y * diff.y + diff.z * diff.z
        }
        return sqrt(sumSq / samples.size)
    }

    private fun gyroRms(samples: List<SynthesizedSensors>): Double {
        var sumSq = 0.0
        for (s in samples) {
            val w = s.raw.gyroscopeRadPerSec
            sumSq += w.x * w.x + w.y * w.y + w.z * w.z
        }
        return sqrt(sumSq / samples.size)
    }

    @Test
    fun `DETERMINISTIC mode is 100 percent reproducible across all 5 profiles`() {
        for (profile in MotionProfile.entries) {
            val cfg = MotionConfiguration(profile, profile.defaults.defaultMount, NoiseProfile.DETERMINISTIC)
            val speed = profile.defaults.defaultMaxSpeed.metersPerSecond
            val runA = collectSeries(cfg, speed, durationSeconds = 4.0, seed = 123L)
            val runB = collectSeries(cfg, speed, durationSeconds = 4.0, seed = 123L)
            val runDiffSeed = collectSeries(cfg, speed, durationSeconds = 4.0, seed = 999L)
            assertEquals(runA, runB, "DETERMINISTIC mismatch for $profile")
            assertEquals(runA, runDiffSeed, "DETERMINISTIC should not depend on seed for $profile")
        }
    }

    @Test
    fun `WALKING produces asymmetric heel-strike impulse, 1_75-2_05 Hz cadence, realistic gyro, and seeded stride modulation`() {
        val walkSpeed = MotionProfile.WALKING.defaults.defaultMaxSpeed.metersPerSecond
        val detCfg = MotionConfiguration(MotionProfile.WALKING, DeviceMount.HANDHELD, NoiseProfile.DETERMINISTIC)
        val noisyCfg = MotionConfiguration(MotionProfile.WALKING, DeviceMount.HANDHELD, NoiseProfile.REALISTIC_NOISE)

        val det = collectSeries(detCfg, walkSpeed, durationSeconds = 10.0)
        val mags = DoubleArray(det.size) { det[it].raw.accelerometerMps2.norm }
        val peakMag = mags.max()
        val minMag = mags.min()
        val peakGyro = det.maxOf { it.raw.gyroscopeRadPerSec.norm }
        val domFreq = dominantFrequencyHz(mags, minHz = 0.5, maxHz = 6.0)

        assertTrue(domFreq in 1.75..2.05, "Expected walking dominant DFT freq in 1.75..2.05 Hz, got $domFreq")
        assertTrue(peakMag in 12.5..14.5, "Expected walking accel peak in 12.5..14.5 m/s^2, got $peakMag")
        assertTrue(minMag in 7.0..8.5, "Expected walking swing dip in 7.0..8.5 m/s^2, got $minMag")
        assertTrue((peakMag - g) > (g - minMag), "Walking heel-strike peak above g (${peakMag - g}) must exceed swing dip (${g - minMag})")
        assertTrue(peakGyro in 0.6..1.6, "Expected walking gyro peak in 0.6..1.6 rad/s, got $peakGyro")

        // REALISTIC_NOISE introduces subtle seeded stride-to-stride variability (peaks vary across strides).
        val noisy = collectSeries(noisyCfg, walkSpeed, durationSeconds = 10.0, seed = 77L)
        val stepPeriodSamples = (sampleRateHz / SensorSynthesizer.walkingCadenceHz(walkSpeed)).toInt()
        val stridePeaks = (0 until 8).map { k ->
            val start = k * stepPeriodSamples
            val end = minOf((k + 1) * stepPeriodSamples, noisy.size)
            (start until end).maxOf { noisy[it].raw.accelerometerMps2.norm }
        }
        val peakSpread = stridePeaks.max() - stridePeaks.min()
        assertTrue(peakSpread > 0.4, "Expected stride-to-stride variability in REALISTIC_NOISE walking, got spread=$peakSpread")
    }

    @Test
    fun `RUNNING produces flight-phase drop, 18-26 mps2 impact spike, 2_65-3_05 Hz cadence, and strong gyro`() {
        val runSpeed = MotionProfile.RUNNING.defaults.defaultMaxSpeed.metersPerSecond
        val detCfg = MotionConfiguration(MotionProfile.RUNNING, DeviceMount.POCKET, NoiseProfile.DETERMINISTIC)
        val noisyCfg = MotionConfiguration(MotionProfile.RUNNING, DeviceMount.POCKET, NoiseProfile.REALISTIC_NOISE)

        val det = collectSeries(detCfg, runSpeed, durationSeconds = 10.0)
        val mags = DoubleArray(det.size) { det[it].raw.accelerometerMps2.norm }
        val peakMag = mags.max()
        val minMag = mags.min()
        val peakGyro = det.maxOf { it.raw.gyroscopeRadPerSec.norm }
        val domFreq = dominantFrequencyHz(mags, minHz = 0.5, maxHz = 8.0)

        assertTrue(domFreq in 2.65..3.05, "Expected running dominant DFT freq in 2.65..3.05 Hz, got $domFreq")
        assertTrue(peakMag in 18.0..26.0, "Expected running landing spike in 18..26 m/s^2, got $peakMag")
        assertTrue(minMag in 2.5..5.0, "Expected running flight-phase dip in 2.5..5.0 m/s^2, got $minMag")
        assertTrue(peakGyro in 2.0..4.2, "Expected running gyro peak in 2.0..4.2 rad/s, got $peakGyro")

        val noisy = collectSeries(noisyCfg, runSpeed, durationSeconds = 10.0, seed = 88L)
        val stepPeriodSamples = (sampleRateHz / SensorSynthesizer.runningCadenceHz(runSpeed)).toInt()
        val stridePeaks = (0 until 10).map { k ->
            val start = k * stepPeriodSamples
            val end = minOf((k + 1) * stepPeriodSamples, noisy.size)
            (start until end).maxOf { noisy[it].raw.accelerometerMps2.norm }
        }
        val peakSpread = stridePeaks.max() - stridePeaks.min()
        assertTrue(peakSpread > 0.8, "Expected stride-to-stride variability in REALISTIC_NOISE running, got spread=$peakSpread")
    }

    @Test
    fun `BIKE produces 1_25-1_55 Hz pedal cadence, pavement vibration RMS, and handlebar micro-steering gyro`() {
        val bikeSpeed = MotionProfile.BIKE.defaults.defaultMaxSpeed.metersPerSecond
        val detCfg = MotionConfiguration(MotionProfile.BIKE, DeviceMount.HANDLEBAR, NoiseProfile.DETERMINISTIC)
        val noisyCfg = MotionConfiguration(MotionProfile.BIKE, DeviceMount.HANDLEBAR, NoiseProfile.REALISTIC_NOISE)

        val det = collectSeries(detCfg, bikeSpeed, durationSeconds = 10.0)
        val mags = DoubleArray(det.size) { det[it].raw.accelerometerMps2.norm }
        val domFreq = dominantFrequencyHz(mags, minHz = 0.5, maxHz = 6.0)
        val detGyroRms = gyroRms(det)

        assertTrue(domFreq in 1.25..1.55, "Expected bike dominant pedal DFT freq in 1.25..1.55 Hz, got $domFreq")
        assertTrue(detGyroRms in 0.10..0.30, "Expected bike handlebar micro-steering gyro RMS in 0.10..0.30 rad/s, got $detGyroRms")

        val noisy = collectSeries(noisyCfg, bikeSpeed, durationSeconds = 10.0, seed = 55L)
        val vibRms = gravityRemovedRms(noisy)
        assertTrue(vibRms in 0.55..1.15, "Expected bike REALISTIC_NOISE vibration RMS in 0.55..1.15 m/s^2, got $vibRms")
    }

    @Test
    fun `CAR produces suspension heave, speed-scaled road vibration, engine-idle at stops, outward body roll, and gyro vibration`() {
        val carSpeed = MotionProfile.CAR.defaults.defaultMaxSpeed.metersPerSecond
        val detCfg = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT, NoiseProfile.DETERMINISTIC)
        val noisyCfg = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT, NoiseProfile.REALISTIC_NOISE)

        // 1. Suspension heave (~1.2-1.8 Hz) in DETERMINISTIC mode.
        val det = collectSeries(detCfg, carSpeed, durationSeconds = 10.0)
        val detZ = DoubleArray(det.size) { det[it].raw.accelerometerMps2.z }
        val heaveFreq = dominantFrequencyHz(detZ, minHz = 0.5, maxHz = 5.0)
        assertTrue(heaveFreq in 1.2..1.8, "Expected CAR suspension heave dominant freq in 1.2..1.8 Hz, got $heaveFreq")

        // 2. Road-surface/chassis vibration RMS (0.25-0.65 m/s^2) scaled smoothly with speed.
        val slowNoisy = collectSeries(noisyCfg, speedMps = 4.0, durationSeconds = 8.0, seed = 19L)
        val fastNoisy = collectSeries(noisyCfg, speedMps = carSpeed, durationSeconds = 8.0, seed = 19L)
        val slowZ = sqrt(slowNoisy.map { (it.raw.accelerometerMps2.z - g).let { d -> d * d } }.average())
        val fastZ = sqrt(fastNoisy.map { (it.raw.accelerometerMps2.z - g).let { d -> d * d } }.average())
        assertTrue(fastZ in 0.25..0.65, "Expected moving CAR vertical RMS in 0.25..0.65 m/s^2, got $fastZ")
        assertTrue(fastZ > slowZ, "Expected higher speed CAR vibration ($fastZ) > slow speed ($slowZ)")

        // 3. Realistic gyro vibration (0.02-0.06 rad/s) in REALISTIC_NOISE.
        val carGyroRms = gyroRms(fastNoisy)
        assertTrue(carGyroRms in 0.02..0.06, "Expected moving CAR gyro RMS in 0.02..0.06 rad/s, got $carGyroRms")

        // 4. Subtle engine-idle vibration (0.06-0.12 m/s^2) when stopped in CAR vs dead-flat STATIONARY in DETERMINISTIC.
        val carStoppedNoisy = collectSeries(noisyCfg, speedMps = 0.0, durationSeconds = 8.0, seed = 19L)
        val idleRms = gravityRemovedRms(carStoppedNoisy)
        assertTrue(idleRms in 0.06..0.12, "Expected CAR engine-idle RMS in 0.06..0.12 m/s^2, got $idleRms")

        // 5. Outward chassis body roll in turns (opposite sign of bike inward lean).
        val straight = SensorSynthesizer.synthesize(frameAt(0.0, speedMps = 12.0), detCfg)
        val rightTurn = SensorSynthesizer.synthesize(
            frameAt(0.0, speedMps = 12.0, accelW = Vec3(12.0 * 0.25, 0.0, 0.0), courseRate = 0.25),
            detCfg,
        )
        // Right turn -> outward roll to the left -> gravity projects positively on +X.
        assertTrue(
            rightTurn.modeled.gravityMps2.x - straight.modeled.gravityMps2.x > 0.1,
            "Expected outward car chassis roll gravity shift on right turn",
        )
    }

    @Test
    fun `STATIONARY hold is exact zero noise in DETERMINISTIC and 0_02-0_04 mps2 MEMS floor in REALISTIC_NOISE`() {
        val detCfg = MotionConfiguration(MotionProfile.STATIONARY, DeviceMount.FLAT, NoiseProfile.DETERMINISTIC)
        val noisyCfg = MotionConfiguration(MotionProfile.STATIONARY, DeviceMount.FLAT, NoiseProfile.REALISTIC_NOISE)

        val det = collectSeries(detCfg, 0.0, durationSeconds = 4.0)
        assertEquals(0.0, gravityRemovedRms(det), 1e-12)
        assertEquals(0.0, gyroRms(det), 1e-12)

        val noisy = collectSeries(noisyCfg, 0.0, durationSeconds = 8.0, seed = 31L)
        val memsRms = gravityRemovedRms(noisy)
        assertTrue(memsRms in 0.02..0.04, "Expected STATIONARY MEMS noise floor in 0.02..0.04 m/s^2, got $memsRms")
    }

    @Test
    fun `all 5 profiles have strictly distinct signatures and coherent attitude, gravity, gyro, and magnetometer`() {
        val profiles = listOf(
            MotionProfile.STATIONARY,
            MotionProfile.CAR,
            MotionProfile.BIKE,
            MotionProfile.WALKING,
            MotionProfile.RUNNING,
        )

        val noisyRmsByProfile = mutableMapOf<MotionProfile, Double>()
        val noisyPeakToPeakByProfile = mutableMapOf<MotionProfile, Double>()
        val noisyGyroRmsByProfile = mutableMapOf<MotionProfile, Double>()

        for (profile in profiles) {
            val speed = profile.defaults.defaultMaxSpeed.metersPerSecond
            val detCfg = MotionConfiguration(profile, profile.defaults.defaultMount, NoiseProfile.DETERMINISTIC)
            val noisyCfg = MotionConfiguration(profile, profile.defaults.defaultMount, NoiseProfile.REALISTIC_NOISE)

            val det = collectSeries(detCfg, speed, durationSeconds = 6.0, seed = 42L)
            // Verify exact physical coherence between attitude quaternion, gravity, linearAccel, gyro, and magnetometer.
            for (i in det.indices) {
                val s = det[i]
                val q = s.attitudeWorldFromBody
                assertTrue(q.isNormalized(1e-6), "Unnormalized quaternion for $profile")

                val expectedGravity = q.conjugate().rotate(Vec3(0.0, 0.0, g))
                assertTrue((s.modeled.gravityMps2 - expectedGravity).norm < 1e-9, "Gravity mismatch for $profile")

                val expectedAccel = s.modeled.gravityMps2 + s.modeled.linearAccelerationMps2
                assertTrue((s.raw.accelerometerMps2 - expectedAccel).norm < 1e-9, "Accel coherence mismatch for $profile")

                val expectedMag = q.conjugate().rotate(SensorSynthesizer.DEFAULT_MAGNETIC_FIELD_ENU_UT)
                assertTrue((s.raw.magneticFieldMicrotesla - expectedMag).norm < 1e-9, "Magnetometer coherence mismatch for $profile")

                if (i > 0) {
                    val prev = det[i - 1]
                    val qDelta = (prev.attitudeWorldFromBody.conjugate() * q.alignedWith(prev.attitudeWorldFromBody)).normalized()
                    val vecNorm = sqrt(qDelta.x * qDelta.x + qDelta.y * qDelta.y + qDelta.z * qDelta.z)
                    val angle = 2.0 * kotlin.math.atan2(vecNorm, qDelta.w)
                    val omegaSecant = if (vecNorm > 1e-12) {
                        val scale = angle / (vecNorm * dt)
                        Vec3(qDelta.x * scale, qDelta.y * scale, qDelta.z * scale)
                    } else {
                        Vec3.ZERO
                    }
                    val omegaAvg = (prev.raw.gyroscopeRadPerSec + s.raw.gyroscopeRadPerSec) * 0.5
                    val err = (omegaSecant - omegaAvg).norm
                    assertTrue(err < 0.15, "Gyro-quaternion coherence error $err rad/s for $profile at step $i")
                }
            }

            val noisy = collectSeries(noisyCfg, speed, durationSeconds = 8.0, seed = 42L)
            noisyRmsByProfile[profile] = gravityRemovedRms(noisy)
            noisyPeakToPeakByProfile[profile] =
                noisy.maxOf { it.raw.accelerometerMps2.norm } - noisy.minOf { it.raw.accelerometerMps2.norm }
            noisyGyroRmsByProfile[profile] = gyroRms(noisy)
        }

        // Strict ordering across all 5 profiles for HAR separability.
        assertTrue(noisyRmsByProfile[MotionProfile.STATIONARY]!! < noisyRmsByProfile[MotionProfile.CAR]!!)
        assertTrue(noisyRmsByProfile[MotionProfile.CAR]!! < noisyRmsByProfile[MotionProfile.BIKE]!!)
        assertTrue(noisyRmsByProfile[MotionProfile.BIKE]!! < noisyRmsByProfile[MotionProfile.WALKING]!!)
        assertTrue(noisyRmsByProfile[MotionProfile.WALKING]!! < noisyRmsByProfile[MotionProfile.RUNNING]!!)

        assertTrue(noisyPeakToPeakByProfile[MotionProfile.STATIONARY]!! < noisyPeakToPeakByProfile[MotionProfile.CAR]!!)
        assertTrue(noisyPeakToPeakByProfile[MotionProfile.CAR]!! < noisyPeakToPeakByProfile[MotionProfile.BIKE]!!)
        assertTrue(noisyPeakToPeakByProfile[MotionProfile.BIKE]!! < noisyPeakToPeakByProfile[MotionProfile.WALKING]!!)
        assertTrue(noisyPeakToPeakByProfile[MotionProfile.WALKING]!! < noisyPeakToPeakByProfile[MotionProfile.RUNNING]!!)

        assertTrue(noisyGyroRmsByProfile[MotionProfile.STATIONARY]!! < noisyGyroRmsByProfile[MotionProfile.CAR]!!)
        assertTrue(noisyGyroRmsByProfile[MotionProfile.CAR]!! < noisyGyroRmsByProfile[MotionProfile.BIKE]!!)
        assertTrue(noisyGyroRmsByProfile[MotionProfile.BIKE]!! < noisyGyroRmsByProfile[MotionProfile.WALKING]!!)
        assertTrue(noisyGyroRmsByProfile[MotionProfile.WALKING]!! < noisyGyroRmsByProfile[MotionProfile.RUNNING]!!)
    }
}
