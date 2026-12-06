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
import kotlin.math.cos
import kotlin.math.sin

class SensorPhysicsTest {
    private val g = SensorSynthesizer.GRAVITY_MPS2
    private val origin = GeoCoordinate(37.42, -122.08)
    private val flatCar = MotionConfiguration(MotionProfile.CAR, DeviceMount.FLAT, NoiseProfile.DETERMINISTIC)

    private fun frame(
        t: Double = 1.0,
        courseRad: Double = 0.0,
        speedMps: Double = 0.0,
        accelW: Vec3 = Vec3.ZERO,
        courseRate: Double = 0.0,
    ): KinematicFrame {
        val normCourse = Geodesy.normalizeCourseRadians(courseRad)
        val forward = Vec3(sin(normCourse), cos(normCourse), 0.0)
        return KinematicFrame(
            executionTimeSeconds = t,
            phaseIndex = 0,
            position = origin,
            velocityEnuMps = forward * speedMps,
            accelerationEnuMps2 = accelW,
            speed = Speed(speedMps),
            courseRadians = normCourse,
            courseRateRadPerSec = courseRate,
            curvaturePerMeter = if (speedMps > 1e-6) courseRate / speedMps else 0.0,
            attitudeWorldFromBody = Quaternion.fromCourseClockwiseFromNorth(normCourse),
            angularVelocityBodyRadPerSec = Vec3(0.0, 0.0, -courseRate),
        )
    }

    @Test
    fun `stationary flat oracle matches (0, 0, +g) accel, (0, 0, 0) gyro, and zero linear accel`() {
        val out = SensorSynthesizer.synthesize(frame(), flatCar)
        assertEquals(0.0, out.raw.accelerometerMps2.x, 1e-9)
        assertEquals(0.0, out.raw.accelerometerMps2.y, 1e-9)
        assertEquals(g, out.raw.accelerometerMps2.z, 1e-9)
        assertEquals(0.0, out.raw.gyroscopeRadPerSec.norm, 1e-9)
        assertEquals(0.0, out.modeled.linearAccelerationMps2.norm, 1e-9)
    }

    @Test
    fun `straight forward acceleration +1_5 and braking 2_0 match analytical oracles`() {
        val accelOut = SensorSynthesizer.synthesize(
            frame(speedMps = 5.0, accelW = Vec3(0.0, 1.5, 0.0)),
            flatCar,
        )
        // CAR includes small deterministic suspension heave (~1.2-1.8 Hz) on top of kinematic acceleration.
        assertEquals(0.0, accelOut.raw.accelerometerMps2.x, 0.15)
        assertEquals(1.5, accelOut.raw.accelerometerMps2.y, 0.15)
        assertEquals(g, accelOut.raw.accelerometerMps2.z, 0.35)

        val brakeOut = SensorSynthesizer.synthesize(
            frame(speedMps = 5.0, accelW = Vec3(0.0, -2.0, 0.0)),
            flatCar,
        )
        assertEquals(0.0, brakeOut.raw.accelerometerMps2.x, 0.15)
        assertEquals(-2.0, brakeOut.raw.accelerometerMps2.y, 0.15)
        assertEquals(g, brakeOut.raw.accelerometerMps2.z, 0.35)
    }

    @Test
    fun `right and left turns at 10 m per s on R=100m match lateral accel and gyro z oracles`() {
        // Heading north: right is +X, left is -X.
        // CAR adds subtle outward chassis body roll (~0.06 rad/g) and suspension coupling.
        val rightOut = SensorSynthesizer.synthesize(
            frame(speedMps = 10.0, accelW = Vec3(1.0, 0.0, 0.0), courseRate = 0.1),
            flatCar,
        )
        assertEquals(1.0, rightOut.raw.accelerometerMps2.x, 0.2)
        assertEquals(0.0, rightOut.raw.accelerometerMps2.y, 0.15)
        assertEquals(g, rightOut.raw.accelerometerMps2.z, 0.4)
        assertEquals(-0.1, rightOut.raw.gyroscopeRadPerSec.z, 1e-3)

        val leftOut = SensorSynthesizer.synthesize(
            frame(speedMps = 10.0, accelW = Vec3(-1.0, 0.0, 0.0), courseRate = -0.1),
            flatCar,
        )
        assertEquals(-1.0, leftOut.raw.accelerometerMps2.x, 0.2)
        assertEquals(0.0, leftOut.raw.accelerometerMps2.y, 0.15)
        assertEquals(g, leftOut.raw.accelerometerMps2.z, 0.4)
        assertEquals(0.1, leftOut.raw.gyroscopeRadPerSec.z, 1e-3)
    }

    @Test
    fun `right 90-degree turn integrated gyro z approaches -pi over 2 with continuous quaternion sign`() {
        val duration = 10.0
        val psiDot = (PI / 2.0) / duration
        val steps = 200
        val dt = duration / steps
        var integratedGyroZ = 0.0
        var prevQ: Quaternion? = null

        for (i in 0 until steps) {
            val t = (i + 0.5) * dt
            val psi = psiDot * t
            val rightW = Vec3(cos(psi), -sin(psi), 0.0)
            val f = frame(t = t, courseRad = psi, speedMps = 10.0, accelW = rightW * (10.0 * psiDot), courseRate = psiDot)
            val s = SensorSynthesizer.synthesize(f, flatCar, previousAttitude = prevQ)
            if (prevQ != null) {
                assertTrue(s.attitudeWorldFromBody.dot(prevQ) >= 0.0, "Quaternion sign flipped at step $i")
            }
            prevQ = s.attitudeWorldFromBody
            integratedGyroZ += s.raw.gyroscopeRadPerSec.z * dt
        }

        assertEquals(-PI / 2.0, integratedGyroZ, 1e-3)
    }

    @Test
    fun `magnetic cardinal headings match north (0, 25, -43_30127) and east (-25, 0, -43_30127)`() {
        val north = SensorSynthesizer.synthesize(frame(courseRad = 0.0), flatCar)
        assertEquals(0.0, north.raw.magneticFieldMicrotesla.x, 1e-6)
        assertEquals(25.0, north.raw.magneticFieldMicrotesla.y, 1e-6)
        assertEquals(-43.30127018922193, north.raw.magneticFieldMicrotesla.z, 1e-5)

        val east = SensorSynthesizer.synthesize(frame(courseRad = PI / 2.0), flatCar)
        assertEquals(-25.0, east.raw.magneticFieldMicrotesla.x, 1e-6)
        assertEquals(0.0, east.raw.magneticFieldMicrotesla.y, 1e-6)
        assertEquals(-43.30127018922193, east.raw.magneticFieldMicrotesla.z, 1e-5)
    }

    @Test
    fun `mount transform rotates gravity cleanly for POCKET upright mount`() {
        val pocket = MotionConfiguration(MotionProfile.STATIONARY, DeviceMount.POCKET, NoiseProfile.DETERMINISTIC)
        val out = SensorSynthesizer.synthesize(frame(), pocket)
        // POCKET pitches +90 deg about +X, so +Y points straight up -> gravity sensor reads (0, +g, 0).
        assertEquals(0.0, out.raw.accelerometerMps2.x, 1e-6)
        assertEquals(g, out.raw.accelerometerMps2.y, 1e-6)
        assertEquals(0.0, out.raw.accelerometerMps2.z, 1e-6)
    }
}
