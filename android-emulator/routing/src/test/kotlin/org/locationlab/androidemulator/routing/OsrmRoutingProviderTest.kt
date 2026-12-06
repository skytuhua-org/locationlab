package org.locationlab.androidemulator.routing

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.MotionProfile
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class OsrmRoutingProviderTest {

    private lateinit var server: MockWebServer

    private val origin = GeoCoordinate(37.7749, -122.4194)
    private val destination = GeoCoordinate(37.7759, -122.4180)

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start(InetAddress.getLoopbackAddress(), 0)
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    private fun baseUrl(): String = "http://127.0.0.1:${server.port}"

    private fun validOsrmBody(): String = """
        {
          "code": "Ok",
          "waypoints": [
            {"distance": 0.0, "location": [-122.4194, 37.7749]},
            {"distance": 0.0, "location": [-122.4180, 37.7759]}
          ],
          "routes": [{
            "distance": 166.0,
            "duration": 15.0,
            "geometry": {
              "type": "LineString",
              "coordinates": [[-122.4194, 37.7749], [-122.4180, 37.7759]]
            },
            "legs": [{
              "annotation": {
                "distance": [166.0],
                "duration": [15.0],
                "speed": [11.06]
              },
              "steps": []
            }]
          }]
        }
    """.trimIndent()

    @Test
    fun `maps MotionProfile to OSRM profile and sends required query parameters`() = runTest {
        val policy = ProviderPolicy(routingBaseUrl = baseUrl())
        val provider = OsrmRoutingProvider(policy)

        val expectedProfiles = listOf(
            MotionProfile.CAR to "driving",
            MotionProfile.BIKE to "cycling",
            MotionProfile.WALKING to "foot",
            MotionProfile.RUNNING to "foot",
        )

        for ((motionProfile, osrmProfile) in expectedProfiles) {
            server.enqueue(MockResponse().setResponseCode(200).setBody(validOsrmBody()))
            val result = provider.route(
                RouteRequest(
                    origin = origin,
                    destination = destination,
                    profile = motionProfile,
                    approachHeadingDegrees = 90.0,
                    generation = 2L,
                ),
            )
            assertTrue(result is RoutingResult.Success, "Failed for $motionProfile: ${result.errorOrNull()}")

            val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!
            val url = recorded.requestUrl!!
            assertEquals(listOf("route", "v1", osrmProfile, "-122.419400,37.774900;-122.418000,37.775900"), url.pathSegments)
            assertEquals("true", url.queryParameter("steps"))
            assertEquals("geojson", url.queryParameter("geometries"))
            assertEquals("full", url.queryParameter("overview"))
            assertEquals("true", url.queryParameter("annotations"))
            assertEquals("90,45;", url.queryParameter("bearings"))
        }
    }

    @Test
    fun `returns InvalidResponse on HTTP 500 with no straight-line fallback`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("internal error"))
        val policy = ProviderPolicy(routingBaseUrl = baseUrl())
        val provider = OsrmRoutingProvider(policy)

        val result = provider.route(RouteRequest(origin, destination, MotionProfile.CAR))
        assertTrue(result is RoutingResult.Failure)
        val err = (result as RoutingResult.Failure).error
        assertTrue(err is RoutingError.InvalidResponse)
        assertEquals(500, (err as RoutingError.InvalidResponse).httpStatus)
    }

    @Test
    fun `returns Timeout when server exceeds policy timeout`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(validOsrmBody())
                .setHeadersDelay(600, TimeUnit.MILLISECONDS),
        )
        val policy = ProviderPolicy(
            routingBaseUrl = baseUrl(),
            timeoutMillis = 150L,
        )
        val provider = OsrmRoutingProvider(policy)

        val result = provider.route(RouteRequest(origin, destination, MotionProfile.CAR))
        assertTrue(result is RoutingResult.Failure)
        assertTrue((result as RoutingResult.Failure).error is RoutingError.Timeout)
    }

    @Test
    fun `rejects oversized response body exceeding policy limit`() = runTest {
        val oversized = "x".repeat(2048)
        server.enqueue(MockResponse().setResponseCode(200).setBody(oversized))
        val policy = ProviderPolicy(
            routingBaseUrl = baseUrl(),
            maxResponseBytes = 512L,
        )
        val provider = OsrmRoutingProvider(policy)

        val result = provider.route(RouteRequest(origin, destination, MotionProfile.CAR))
        assertTrue(result is RoutingResult.Failure)
        assertTrue((result as RoutingResult.Failure).error is RoutingError.ProviderPolicyViolation)
    }

    @Test
    fun `returns Offline when endpoint is unreachable`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        val policy = ProviderPolicy(routingBaseUrl = baseUrl())
        val provider = OsrmRoutingProvider(policy)

        val result = provider.route(RouteRequest(origin, destination, MotionProfile.CAR))
        assertTrue(result is RoutingResult.Failure)
        assertTrue((result as RoutingResult.Failure).error is RoutingError.Offline)
    }

    @Test
    fun `cancels in-flight HTTP call when coroutine is cancelled`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(validOsrmBody())
                .setHeadersDelay(5, TimeUnit.SECONDS),
        )
        val policy = ProviderPolicy(
            routingBaseUrl = baseUrl(),
            timeoutMillis = 10_000L,
        )
        val provider = OsrmRoutingProvider(policy)

        var caughtCancellation = false
        val job = launch(Dispatchers.Default) {
            try {
                provider.route(RouteRequest(origin, destination, MotionProfile.CAR))
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }
        // Wait until MockWebServer has received the in-flight request before cancelling.
        server.takeRequest(2, TimeUnit.SECONDS)
        delay(25)
        job.cancel()
        job.join()
        assertTrue(caughtCancellation)
    }
}
