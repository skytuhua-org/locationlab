package org.locationlab.androidemulator.routing

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.GeoCoordinate
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class NominatimSearchProviderTest {

    private lateinit var server: MockWebServer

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

    @Test
    fun `parses Nominatim results with bounded limit and search provenance`() = runTest {
        val body = """
            [
              {
                "place_id": 101,
                "lat": "37.7749",
                "lon": "-122.4194",
                "name": "San Francisco City Hall",
                "display_name": "San Francisco City Hall, 1 Dr Carlton B Goodlett Pl, San Francisco, CA",
                "category": "building"
              },
              {
                "place_id": 102,
                "lat": "37.7897",
                "lon": "-122.4014",
                "name": "Salesforce Tower",
                "display_name": "Salesforce Tower, 415 Mission St, San Francisco, CA",
                "category": "office"
              },
              {
                "place_id": 103,
                "lat": "37.8024",
                "lon": "-122.4058",
                "name": "Coit Tower",
                "display_name": "Coit Tower, 1 Telegraph Hill Blvd, San Francisco, CA",
                "category": "tourism"
              }
            ]
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))

        val policy = ProviderPolicy(
            searchBaseUrl = baseUrl(),
            maxSearchResults = 2,
        )
        val provider = NominatimSearchProvider(policy)

        val result = provider.search(
            PlaceSearchRequest(
                query = "San Francisco",
                near = GeoCoordinate(37.7749, -122.4194),
                limit = 10,
                explicitSubmit = true,
            ),
        )
        assertTrue(result is RoutingResult.Success, "Unexpected error: ${result.errorOrNull()}")
        val places = (result as RoutingResult.Success).value
        assertEquals(2, places.size)
        assertEquals("San Francisco City Hall", places[0].name)
        assertEquals(37.7749, places[0].coordinate.latitudeDegrees, 1e-6)
        assertEquals(-122.4194, places[0].coordinate.longitudeDegrees, 1e-6)
        assertEquals(CoordinateProvenance.SEARCH_RESULT, places[0].coordinate.provenance)

        val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!
        val url = recorded.requestUrl!!
        assertEquals("San Francisco", url.queryParameter("q"))
        assertEquals("jsonv2", url.queryParameter("format"))
        assertEquals("2", url.queryParameter("limit"))
        assertTrue(url.queryParameter("viewbox") != null)
    }

    @Test
    fun `blocks non-explicit-submit autocomplete search requests`() = runTest {
        val policy = ProviderPolicy(searchBaseUrl = baseUrl())
        val provider = NominatimSearchProvider(policy)

        val result = provider.search(PlaceSearchRequest(query = "Coffee", explicitSubmit = false))
        assertTrue(result is RoutingResult.Failure)
        assertTrue((result as RoutingResult.Failure).error is RoutingError.ProviderPolicyViolation)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `rejects invalid coordinates in Nominatim response`() = runTest {
        val body = """[{"place_id": 1, "lat": "95.0", "lon": "-122.4", "display_name": "Invalid Place"}]"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))
        val policy = ProviderPolicy(searchBaseUrl = baseUrl())
        val provider = NominatimSearchProvider(policy)

        val result = provider.search(PlaceSearchRequest(query = "Invalid"))
        assertTrue(result is RoutingResult.Failure)
        assertTrue((result as RoutingResult.Failure).error is RoutingError.InvalidResponse)
    }

    @Test
    fun `returns InvalidResponse on HTTP 500`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("server error"))
        val provider = NominatimSearchProvider(ProviderPolicy(searchBaseUrl = baseUrl()))
        val result = provider.search(PlaceSearchRequest(query = "Test"))
        assertTrue(result is RoutingResult.Failure)
        val err = (result as RoutingResult.Failure).error
        assertTrue(err is RoutingError.InvalidResponse)
        assertEquals(500, (err as RoutingError.InvalidResponse).httpStatus)
    }

    @Test
    fun `rejects oversized Nominatim response body`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("a".repeat(1024)))
        val provider = NominatimSearchProvider(
            ProviderPolicy(searchBaseUrl = baseUrl(), maxResponseBytes = 128L),
        )
        val result = provider.search(PlaceSearchRequest(query = "Test"))
        assertTrue(result is RoutingResult.Failure && result.error is RoutingError.ProviderPolicyViolation)
    }

    @Test
    fun `returns Timeout when Nominatim server exceeds policy timeout`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("[]")
                .setHeadersDelay(500, TimeUnit.MILLISECONDS),
        )
        val provider = NominatimSearchProvider(
            ProviderPolicy(searchBaseUrl = baseUrl(), timeoutMillis = 120L),
        )
        val result = provider.search(PlaceSearchRequest(query = "Test"))
        assertTrue(result is RoutingResult.Failure && result.error is RoutingError.Timeout)
    }

    @Test
    fun `returns Offline when Nominatim endpoint is unreachable`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        val provider = NominatimSearchProvider(ProviderPolicy(searchBaseUrl = baseUrl()))
        val result = provider.search(PlaceSearchRequest(query = "Test"))
        assertTrue(result is RoutingResult.Failure && result.error is RoutingError.Offline)
    }
}
