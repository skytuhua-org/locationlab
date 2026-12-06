package org.locationlab.androidemulator.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class UnitsTest {
    @Test
    fun `converts kilometers per hour and meters per second`() {
        val speed = Speed.fromKilometersPerHour(58.0)

        assertEquals(58.0 / 3.6, speed.metersPerSecond, 1e-12)
        assertEquals(58.0, speed.kilometersPerHour, 1e-12)
    }

    @Test
    fun `converts knots distinctly from kilometers per hour`() {
        val knots = UnitConversions.mpsToKnots(10.0)

        assertEquals(19.4384449244, knots, 1e-9)
        assertEquals(10.0, UnitConversions.knotsToMps(knots), 1e-12)
        assertNotEquals(UnitConversions.mpsToKmh(10.0), knots)
        assertEquals(knots, Speed.fromKnots(knots).knots, 1e-12)
    }

    @Test
    fun `all conversions reject non-finite input`() {
        val invalidValues = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
        for (value in invalidValues) {
            assertThrows(IllegalArgumentException::class.java) { UnitConversions.kmhToMps(value) }
            assertThrows(IllegalArgumentException::class.java) { UnitConversions.mpsToKmh(value) }
            assertThrows(IllegalArgumentException::class.java) { UnitConversions.mpsToKnots(value) }
            assertThrows(IllegalArgumentException::class.java) { UnitConversions.knotsToMps(value) }
            assertThrows(IllegalArgumentException::class.java) { Speed(value) }
        }
    }

    @Test
    fun `speed rejects negative values and pins product limits`() {
        assertThrows(IllegalArgumentException::class.java) { Speed(-0.01) }
        assertEquals(58.0 / 3.6, SpeedLimits.DEFAULT_DYNAMIC_MAX.metersPerSecond, 1e-12)
        assertEquals(200.0 / 3.6, SpeedLimits.PRODUCT_MAX.metersPerSecond, 1e-12)
    }

    @Test
    fun `playback rate contains all sixteen ordered quarter steps`() {
        assertEquals((1..16).toList(), PlaybackRate.ALL.map(PlaybackRate::step))
        assertEquals((1..16).map { it * 0.25 }, PlaybackRate.ALL.map(PlaybackRate::multiplier))
        assertEquals(PlaybackRate.fromStep(4), PlaybackRate.ONE_X)
    }

    @Test
    fun `playback rate rejects unsupported steps and multipliers`() {
        for (multiplier in listOf(0.3, 0.0, 4.25, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { PlaybackRate.of(multiplier) }
        }
        for (step in listOf(0, 17)) {
            assertThrows(IllegalArgumentException::class.java) { PlaybackRate.fromStep(step) }
        }
    }
}
