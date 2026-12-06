package org.locationlab.androidemulator.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class GeoCoordinateTest {
    @Test
    fun `coordinate bounds are inclusive`() {
        assertEquals(90.0, GeoCoordinate(90.0, 180.0).latitudeDegrees)
        assertEquals(-90.0, GeoCoordinate(-90.0, -180.0).latitudeDegrees)
    }

    @Test
    fun `coordinates reject values just outside bounds`() {
        assertThrows(IllegalArgumentException::class.java) { GeoCoordinate(90.000001, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { GeoCoordinate(-90.000001, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { GeoCoordinate(0.0, 180.000001) }
        assertThrows(IllegalArgumentException::class.java) { GeoCoordinate(0.0, -180.000001) }
    }

    @Test
    fun `coordinates reject non-finite latitude longitude and altitude`() {
        for (value in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { GeoCoordinate(value, 0.0) }
            assertThrows(IllegalArgumentException::class.java) { GeoCoordinate(0.0, value) }
            assertThrows(IllegalArgumentException::class.java) { GeoCoordinate(0.0, 0.0, value) }
        }
    }

    @Test
    fun `known altitude datum requires altitude`() {
        assertThrows(IllegalArgumentException::class.java) {
            GeoCoordinate(0.0, 0.0, altitudeDatum = AltitudeDatum.WGS84_ELLIPSOID)
        }
    }

    @Test
    fun `orNull returns null for invalid coordinates and a value for valid coordinates`() {
        assertNull(GeoCoordinate.orNull(91.0, 0.0))
        assertEquals(GeoCoordinate(10.0, 20.0), GeoCoordinate.orNull(10.0, 20.0))
    }

    @Test
    fun `coordinate round trips through JSON`() {
        val coordinate = GeoCoordinate(
            47.6062,
            -122.3321,
            56.0,
            AltitudeDatum.MEAN_SEA_LEVEL,
            CoordinateProvenance.USER_SELECTED,
        )
        val encoded = Json.encodeToString(coordinate)

        assertEquals(coordinate, Json.decodeFromString<GeoCoordinate>(encoded))
    }
}
