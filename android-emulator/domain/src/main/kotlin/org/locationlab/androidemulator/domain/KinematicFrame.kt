package org.locationlab.androidemulator.domain

import kotlinx.serialization.Serializable
import kotlin.math.acos
import kotlin.math.max

@Serializable
data class Vec3(val x: Double, val y: Double, val z: Double) {
    init {
        require(x.isFinite() && y.isFinite() && z.isFinite())
    }

    operator fun plus(other: Vec3) = Vec3(x + other.x, y + other.y, z + other.z)

    operator fun minus(other: Vec3) = Vec3(x - other.x, y - other.y, z - other.z)

    operator fun times(scalar: Double): Vec3 {
        require(scalar.isFinite())
        return Vec3(x * scalar, y * scalar, z * scalar)
    }

    operator fun unaryMinus() = Vec3(-x, -y, -z)

    fun dot(other: Vec3): Double = x * other.x + y * other.y + z * other.z

    fun cross(other: Vec3) =
        Vec3(
            y * other.z - z * other.y,
            z * other.x - x * other.z,
            x * other.y - y * other.x,
        )

    val norm: Double
        get() = Math.hypot(Math.hypot(x, y), z)

    fun normalized(): Vec3 {
        val magnitude = norm
        require(magnitude.isFinite() && magnitude > 0.0)
        return this * (1.0 / magnitude)
    }

    companion object {
        val ZERO = Vec3(0.0, 0.0, 0.0)
        val UNIT_X = Vec3(1.0, 0.0, 0.0)
        val UNIT_Y = Vec3(0.0, 1.0, 0.0)
        val UNIT_Z = Vec3(0.0, 0.0, 1.0)
    }
}

/**
 * Rotations map body-frame vectors into world ENU (east, north, up); body is the
 * Android device frame. Courses are clockwise from north, so their attitude rotates
 * around world +Z by the negative course angle.
 */
@Serializable
data class Quaternion(val w: Double, val x: Double, val y: Double, val z: Double) {
    init {
        require(w.isFinite() && x.isFinite() && y.isFinite() && z.isFinite())
        require(norm > 0.0)
    }

    val norm: Double
        get() = Math.hypot(Math.hypot(w, x), Math.hypot(y, z))

    fun normalized(): Quaternion {
        val magnitude = norm
        return Quaternion(w / magnitude, x / magnitude, y / magnitude, z / magnitude)
    }

    fun conjugate() = Quaternion(w, -x, -y, -z)

    fun inverse(): Quaternion {
        val normalized = normalized()
        return Quaternion(
            normalized.w / norm,
            -normalized.x / norm,
            -normalized.y / norm,
            -normalized.z / norm,
        )
    }

    operator fun times(other: Quaternion) =
        Quaternion(
            w * other.w - x * other.x - y * other.y - z * other.z,
            w * other.x + x * other.w + y * other.z - z * other.y,
            w * other.y - x * other.z + y * other.w + z * other.x,
            w * other.z + x * other.y - y * other.x + z * other.w,
        )

    fun rotate(vector: Vec3): Vec3 {
        val rotation = normalized()
        val vectorPart = Vec3(rotation.x, rotation.y, rotation.z)
        val doubledCross = vectorPart.cross(vector) * 2.0
        return vector + doubledCross * rotation.w + vectorPart.cross(doubledCross)
    }

    fun dot(other: Quaternion): Double = w * other.w + x * other.x + y * other.y + z * other.z

    fun isNormalized(tolerance: Double = 1e-9): Boolean {
        require(tolerance.isFinite() && tolerance >= 0.0)
        return kotlin.math.abs(norm - 1.0) <= tolerance
    }

    fun alignedWith(previous: Quaternion): Quaternion = if (dot(previous) < 0.0) {
        Quaternion(-w, -x, -y, -z)
    } else {
        this
    }

    fun angleTo(other: Quaternion): Double {
        val cosine = kotlin.math.abs(normalized().dot(other.normalized())).coerceIn(0.0, 1.0)
        return 2.0 * acos(cosine)
    }

    companion object {
        val IDENTITY = Quaternion(1.0, 0.0, 0.0, 0.0)

        fun fromAxisAngle(axis: Vec3, angleRadians: Double): Quaternion {
            require(angleRadians.isFinite())
            val normalizedAxis = axis.normalized()
            val halfAngle = angleRadians / 2.0
            val scale = kotlin.math.sin(halfAngle)
            return Quaternion(
                kotlin.math.cos(halfAngle),
                normalizedAxis.x * scale,
                normalizedAxis.y * scale,
                normalizedAxis.z * scale,
            ).normalized()
        }

        fun fromCourseClockwiseFromNorth(courseRadians: Double): Quaternion {
            require(courseRadians.isFinite())
            return fromAxisAngle(Vec3.UNIT_Z, -courseRadians)
        }
    }
}

@Serializable
data class KinematicFrame(
    val executionTimeSeconds: Double,
    val phaseIndex: Int,
    val position: GeoCoordinate,
    val velocityEnuMps: Vec3,
    val accelerationEnuMps2: Vec3,
    val speed: Speed,
    val courseRadians: Double,
    val courseRateRadPerSec: Double,
    val curvaturePerMeter: Double,
    val attitudeWorldFromBody: Quaternion,
    val angularVelocityBodyRadPerSec: Vec3,
) {
    init {
        require(executionTimeSeconds.isFinite() && executionTimeSeconds >= 0.0)
        require(phaseIndex >= 0)
        require(courseRadians.isFinite() && courseRadians >= 0.0 && courseRadians < 2.0 * Math.PI)
        require(courseRateRadPerSec.isFinite())
        require(curvaturePerMeter.isFinite())
        require(attitudeWorldFromBody.isNormalized(1e-6))
    }

    val isStationary: Boolean
        get() = speed == Speed.ZERO && accelerationEnuMps2.norm == 0.0
}
