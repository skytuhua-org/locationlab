package org.locationlab.androidemulator.domain

import io.kotest.property.Arb
import io.kotest.property.checkAll
import io.kotest.property.arbitrary.double
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QuaternionTest {
    @Test
    fun `random nonzero quaternions normalize to unit length`() = runTest {
        checkAll(
            200,
            Arb.double(-10.0..10.0),
            Arb.double(-10.0..10.0),
            Arb.double(-10.0..10.0),
            Arb.double(-10.0..10.0),
        ) { w, x, y, z ->
            val quaternion = if (w == 0.0 && x == 0.0 && y == 0.0 && z == 0.0) {
                Quaternion.IDENTITY
            } else {
                Quaternion(w, x, y, z)
            }
            assertEquals(1.0, quaternion.normalized().norm, 1e-12)
        }
    }

    @Test
    fun `rotation preserves vector norm`() = runTest {
        checkAll(
            200,
            Arb.double(-10.0..10.0),
            Arb.double(-10.0..10.0),
            Arb.double(-10.0..10.0),
            Arb.double(-10.0..10.0),
            Arb.double(-10.0..10.0),
            Arb.double(-10.0..10.0),
            Arb.double(-10.0..10.0),
        ) { w, x, y, z, vx, vy, vz ->
            val quaternion = Quaternion(1.0 + kotlin.math.abs(w), x, y, z)
            val vector = Vec3(vx, vy, vz)
            assertEquals(vector.norm, quaternion.rotate(vector).norm, 1e-12)
        }
    }

    @Test
    fun `alignedWith chooses the sign closest to the prior quaternion`() {
        val quaternion = Quaternion(0.0, 1.0, 0.0, 0.0)
        val opposite = Quaternion(0.0, -1.0, 0.0, 0.0)
        val aligned = quaternion.alignedWith(opposite)

        assertEquals(quaternion, quaternion.alignedWith(quaternion))
        assertEquals(opposite.x, aligned.x, 0.0)
        assertTrue(aligned.dot(opposite) >= 0.0)
    }

    @Test
    fun `antipodal quaternion representations have zero angle`() {
        val quaternion = Quaternion.fromAxisAngle(Vec3.UNIT_Y, 1.2)

        assertEquals(0.0, quaternion.angleTo(Quaternion(-quaternion.w, -quaternion.x, -quaternion.y, -quaternion.z)), 1e-12)
    }

    @Test
    fun `course attitude maps forward to north and east`() {
        val north = Quaternion.fromCourseClockwiseFromNorth(0.0).rotate(Vec3.UNIT_Y)
        val east = Quaternion.fromCourseClockwiseFromNorth(Math.PI / 2.0).rotate(Vec3.UNIT_Y)

        assertVectorEquals(Vec3(0.0, 1.0, 0.0), north)
        assertVectorEquals(Vec3(1.0, 0.0, 0.0), east)
    }

    @Test
    fun `east-facing device observes the expected magnetic field`() {
        val worldField = Vec3(0.0, 25.0, -43.30127)
        val bodyField = Quaternion.fromCourseClockwiseFromNorth(Math.PI / 2.0).inverse().rotate(worldField)

        assertVectorEquals(Vec3(-25.0, 0.0, -43.30127), bodyField)
    }

    @Test
    fun `Hamilton product is associative and inverse returns identity`() {
        val first = Quaternion(1.0, 2.0, 3.0, 4.0)
        val second = Quaternion(2.0, -1.0, 0.5, 3.0)
        val third = Quaternion(-3.0, 2.0, 1.0, 0.25)
        val left = first * second * third
        val right = first * (second * third)

        assertQuaternionEquals(left, right)
        assertQuaternionEquals(Quaternion.IDENTITY, first * first.inverse())
    }

    @Test
    fun `zero quaternion and zero vector normalization are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { Quaternion(0.0, 0.0, 0.0, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { Vec3.ZERO.normalized() }
    }

    @Test
    fun `vector operations follow Cartesian algebra and reject non-finite values`() {
        val first = Vec3(1.0, 2.0, 3.0)
        val second = Vec3(4.0, 5.0, 6.0)

        assertEquals(Vec3(5.0, 7.0, 9.0), first + second)
        assertEquals(Vec3(3.0, 3.0, 3.0), second - first)
        assertEquals(Vec3(2.0, 4.0, 6.0), first * 2.0)
        assertEquals(Vec3(-1.0, -2.0, -3.0), -first)
        assertEquals(32.0, first.dot(second))
        assertEquals(Vec3(-3.0, 6.0, -3.0), first.cross(second))
        assertEquals(1.0, Vec3(3.0, 0.0, 4.0).normalized().norm, 1e-12)
        assertEquals(Vec3.ZERO, Quaternion.IDENTITY.rotate(Vec3.ZERO))
        assertThrows(IllegalArgumentException::class.java) { Vec3(Double.NaN, 0.0, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { first * Double.POSITIVE_INFINITY }
        assertThrows(IllegalArgumentException::class.java) { Quaternion(1.0, Double.NaN, 0.0, 0.0) }
        assertFalse(first.norm == 0.0)
        assertNotEquals(Quaternion.IDENTITY, Quaternion(0.5, 0.0, 0.0, 0.0))
    }

    private fun assertVectorEquals(expected: Vec3, actual: Vec3) {
        assertEquals(expected.x, actual.x, 1e-9)
        assertEquals(expected.y, actual.y, 1e-9)
        assertEquals(expected.z, actual.z, 1e-9)
    }

    private fun assertQuaternionEquals(expected: Quaternion, actual: Quaternion) {
        assertEquals(expected.w, actual.w, 1e-12)
        assertEquals(expected.x, actual.x, 1e-12)
        assertEquals(expected.y, actual.y, 1e-12)
        assertEquals(expected.z, actual.z, 1e-12)
    }
}
