package org.locationlab.androidemulator.routing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.MotionProfile

class RouteNormalizerTest {

    private val origin = GeoCoordinate(37.7749, -122.4194)
    private val mid = GeoCoordinate(37.7759, -122.4194)
    private val destination = GeoCoordinate(37.7759, -122.4180)
    private val provenance = ProviderProvenance(
        providerId = "osrm",
        endpointHost = "https://routing.internal.example",
        attribution = "Test attribution",
    )

    private fun baseRequest() = RouteRequest(
        origin = origin,
        destination = destination,
        profile = MotionProfile.CAR,
        generation = 7L,
    )

    @Test
    fun `converts GeoJSON lon-lat arrays into validated lat-lon GeoCoordinates`() {
        val result = RouteNormalizer.normalizeLonLat(listOf(-122.4194, 37.7749))
        assertTrue(result is RoutingResult.Success)
        val coord = (result as RoutingResult.Success).value
        assertEquals(37.7749, coord.latitudeDegrees, 1e-9)
        assertEquals(-122.4194, coord.longitudeDegrees, 1e-9)
        assertEquals(CoordinateProvenance.ROUTE_PROVIDER, coord.provenance)
    }

    @Test
    fun `rejects invalid coordinates at normalization boundary`() {
        val cases = listOf(
            listOf(-122.4194),
            listOf(-122.4194, 91.0),
            listOf(-181.0, 37.7749),
            listOf(Double.NaN, 37.7749),
            listOf(-122.4194, Double.POSITIVE_INFINITY),
            listOf(-122.4194, 37.7749, 10.0, 20.0),
        )
        for (raw in cases) {
            val res = RouteNormalizer.normalizeLonLat(raw)
            assertTrue(res is RoutingResult.Failure, "Expected failure for $raw")
            assertTrue((res as RoutingResult.Failure).error is RoutingError.InvalidResponse)
        }
    }

    @Test
    fun `keeps estimatedTravelSpeedMps strictly separate from knownSpeedLimitMps`() {
        val json = """
            {
              "code": "Ok",
              "waypoints": [
                {"distance": 0.0, "location": [-122.4194, 37.7749]},
                {"distance": 0.0, "location": [-122.4180, 37.7759]}
              ],
              "routes": [{
                "distance": 234.5,
                "duration": 20.0,
                "geometry": {
                  "type": "LineString",
                  "coordinates": [
                    [-122.4194, 37.7749],
                    [-122.4194, 37.7759],
                    [-122.4180, 37.7759]
                  ]
                },
                "legs": [{
                  "distance": 234.5,
                  "duration": 20.0,
                  "annotation": {
                    "distance": [111.2, 123.3],
                    "duration": [10.0, 10.0],
                    "speed": [11.12, 12.33],
                    "maxspeed": [
                      {"unknown": true},
                      {"speed": 50, "unit": "km/h"}
                    ]
                  },
                  "steps": [
                    {
                      "distance": 111.2,
                      "duration": 10.0,
                      "name": "Market St",
                      "maneuver": {"type": "depart", "location": [-122.4194, 37.7749], "bearing_after": 0},
                      "intersections": [
                        {"location": [-122.4194, 37.7749], "bearings": [0, 180], "entry": [true, false], "out": 0}
                      ]
                    },
                    {
                      "distance": 123.3,
                      "duration": 10.0,
                      "name": "Mission St",
                      "maneuver": {"type": "turn", "modifier": "right", "location": [-122.4194, 37.7759], "bearing_before": 0, "bearing_after": 90},
                      "intersections": [
                        {"location": [-122.4194, 37.7759], "bearings": [0, 90, 180, 270], "entry": [true, true, false, true], "in": 2, "out": 1}
                      ]
                    },
                    {
                      "distance": 0.0,
                      "duration": 0.0,
                      "name": "",
                      "maneuver": {"type": "arrive", "location": [-122.4180, 37.7759], "bearing_before": 90},
                      "intersections": []
                    }
                  ]
                }]
              }]
            }
        """.trimIndent()

        val result = RouteNormalizer.normalizeOsrmResponse(baseRequest(), json, provenance)
        assertTrue(result is RoutingResult.Success, "Unexpected failure: ${result.errorOrNull()}")
        val route = (result as RoutingResult.Success).value

        assertEquals(3, route.coordinates.size)
        assertEquals(37.7749, route.coordinates[0].latitudeDegrees, 1e-6)
        assertEquals(-122.4194, route.coordinates[0].longitudeDegrees, 1e-6)
        assertEquals(7L, route.generation)

        assertEquals(2, route.annotations.size)
        // Segment 0: estimatedTravelSpeedMps is present, but maxspeed is unknown -> knownSpeedLimitMps MUST be null
        assertEquals(11.12, route.annotations[0].estimatedTravelSpeedMps!!, 1e-6)
        assertNull(route.annotations[0].knownSpeedLimitMps)
        assertFalse(route.annotations[0].isSpeedLimitKnown)

        // Segment 1: both present and distinct
        assertEquals(12.33, route.annotations[1].estimatedTravelSpeedMps!!, 1e-6)
        assertNotNull(route.annotations[1].knownSpeedLimitMps)
        assertEquals(50.0 / 3.6, route.annotations[1].knownSpeedLimitMps!!, 1e-6)
        assertTrue(route.annotations[1].isSpeedLimitKnown)

        // Intersection candidate extracted at the 4-way junction
        assertEquals(1, route.intersectionCandidates.size)
        assertEquals(37.7759, route.intersectionCandidates[0].coordinate.latitudeDegrees, 1e-6)
        assertEquals(111.2, route.intersectionCandidates[0].distanceAlongRouteMeters, 1e-6)
        assertTrue(route.intersectionCandidates[0].eligibleForSyntheticTrafficStop)
    }

    @Test
    fun `without maxspeed array estimated speed never populates knownSpeedLimitMps`() {
        val json = """
            {
              "code": "Ok",
              "waypoints": [
                {"distance": 0.0, "location": [-122.4194, 37.7749]},
                {"distance": 0.0, "location": [-122.4180, 37.7759]}
              ],
              "routes": [{
                "distance": 150.0,
                "duration": 10.0,
                "geometry": {
                  "type": "LineString",
                  "coordinates": [[-122.4194, 37.7749], [-122.4180, 37.7759]]
                },
                "legs": [{
                  "annotation": {
                    "distance": [150.0],
                    "duration": [10.0],
                    "speed": [15.0]
                  },
                  "steps": []
                }]
              }]
            }
        """.trimIndent()

        val route = (RouteNormalizer.normalizeOsrmResponse(baseRequest(), json, provenance) as RoutingResult.Success).value
        assertEquals(1, route.annotations.size)
        assertEquals(15.0, route.annotations[0].estimatedTravelSpeedMps!!, 1e-6)
        assertNull(route.annotations[0].knownSpeedLimitMps)
    }

    @Test
    fun `rejects unmatched annotation array lengths`() {
        val json = """
            {
              "code": "Ok",
              "waypoints": [
                {"distance": 0.0, "location": [-122.4194, 37.7749]},
                {"distance": 0.0, "location": [-122.4180, 37.7759]}
              ],
              "routes": [{
                "distance": 234.5,
                "duration": 20.0,
                "geometry": {
                  "type": "LineString",
                  "coordinates": [
                    [-122.4194, 37.7749],
                    [-122.4194, 37.7759],
                    [-122.4180, 37.7759]
                  ]
                },
                "legs": [{
                  "annotation": {
                    "distance": [111.2],
                    "duration": [10.0, 10.0],
                    "speed": [11.12, 12.33]
                  },
                  "steps": []
                }]
              }]
            }
        """.trimIndent()

        val result = RouteNormalizer.normalizeOsrmResponse(baseRequest(), json, provenance)
        assertTrue(result is RoutingResult.Failure)
        val err = (result as RoutingResult.Failure).error
        assertTrue(err is RoutingError.InvalidResponse)
        assertTrue(err.message.contains("length", ignoreCase = true))
    }

    @Test
    fun `accepts snap offset at or below 5m and labels it as modeled off-road connector`() {
        // ~3.3 meters north of origin (0.00003 deg lat ~= 3.33 m)
        val json = """
            {
              "code": "Ok",
              "waypoints": [
                {"distance": 3.3, "location": [-122.4194, 37.77493]},
                {"distance": 0.0, "location": [-122.4180, 37.7759]}
              ],
              "routes": [{
                "distance": 150.0,
                "duration": 10.0,
                "geometry": {
                  "type": "LineString",
                  "coordinates": [[-122.4194, 37.77493], [-122.4180, 37.7759]]
                },
                "legs": []
              }]
            }
        """.trimIndent()

        val result = RouteNormalizer.normalizeOsrmResponse(baseRequest(), json, provenance, maxSnapOffsetMeters = 5.0)
        assertTrue(result is RoutingResult.Success, "Unexpected error: ${result.errorOrNull()}")
        val route = (result as RoutingResult.Success).value
        assertTrue(route.originSnap.offsetMeters in 3.0..4.0)
        assertTrue(route.originSnap.modeledOffRoadConnector)
        assertFalse(route.destinationSnap.modeledOffRoadConnector)
        assertTrue(route.hasModeledEndpointConnector)
    }

    @Test
    fun `rejects snap offset exceeding 5m with SnapOffsetExceeded`() {
        // ~11.1 meters north of destination (0.0001 deg lat ~= 11.1 m)
        val json = """
            {
              "code": "Ok",
              "waypoints": [
                {"distance": 0.0, "location": [-122.4194, 37.7749]},
                {"distance": 11.1, "location": [-122.4180, 37.7760]}
              ],
              "routes": [{
                "distance": 150.0,
                "duration": 10.0,
                "geometry": {
                  "type": "LineString",
                  "coordinates": [[-122.4194, 37.7749], [-122.4180, 37.7760]]
                },
                "legs": []
              }]
            }
        """.trimIndent()

        val result = RouteNormalizer.normalizeOsrmResponse(baseRequest(), json, provenance, maxSnapOffsetMeters = 5.0)
        assertTrue(result is RoutingResult.Failure)
        val err = (result as RoutingResult.Failure).error
        assertTrue(err is RoutingError.SnapOffsetExceeded)
        val snapErr = err as RoutingError.SnapOffsetExceeded
        assertEquals(EndpointKind.DESTINATION, snapErr.endpoint)
        assertTrue(snapErr.offsetMeters > 5.0)
        assertEquals(5.0, snapErr.maxAllowedMeters)
    }

    @Test
    fun `maps OSRM NoRoute code to NoRouteFound`() {
        val json = """{"code": "NoRoute", "message": "Impossible route between points"}"""
        val result = RouteNormalizer.normalizeOsrmResponse(baseRequest(), json, provenance)
        assertTrue(result is RoutingResult.Failure)
        assertTrue((result as RoutingResult.Failure).error is RoutingError.NoRouteFound)
    }
}
