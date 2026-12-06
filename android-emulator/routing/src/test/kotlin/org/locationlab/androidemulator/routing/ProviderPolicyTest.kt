package org.locationlab.androidemulator.routing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.GeoCoordinate

class ProviderPolicyTest {

    @Test
    fun `rejects missing or blank endpoints with no implicit public demo defaults`() {
        val defaultPolicy = ProviderPolicy()
        val routingCheck = defaultPolicy.validateRoutingEndpoint()
        val searchCheck = defaultPolicy.validateSearchEndpoint()

        assertTrue(routingCheck is RoutingResult.Failure)
        assertTrue((routingCheck as RoutingResult.Failure).error is RoutingError.ProviderPolicyViolation)
        assertTrue(searchCheck is RoutingResult.Failure)
        assertTrue((searchCheck as RoutingResult.Failure).error is RoutingError.ProviderPolicyViolation)
    }

    @Test
    fun `blocks hardcoded public demo endpoints`() {
        val osrmDemo = ProviderPolicy(routingBaseUrl = "https://router.project-osrm.org")
        val nominatimDemo = ProviderPolicy(searchBaseUrl = "https://nominatim.openstreetmap.org")

        assertTrue(osrmDemo.validateRoutingEndpoint().errorOrNull() is RoutingError.ProviderPolicyViolation)
        assertTrue(nominatimDemo.validateSearchEndpoint().errorOrNull() is RoutingError.ProviderPolicyViolation)
    }

    @Test
    fun `requires HTTPS for remote hosts while allowing HTTP on loopback`() {
        val cleartextRemote = ProviderPolicy(routingBaseUrl = "http://routing.example.com")
        assertTrue(cleartextRemote.validateRoutingEndpoint().errorOrNull() is RoutingError.ProviderPolicyViolation)

        val httpsRemote = ProviderPolicy(routingBaseUrl = "https://routing.example.com")
        assertTrue(httpsRemote.validateRoutingEndpoint().isSuccess)

        val loopbackHttp = ProviderPolicy(routingBaseUrl = "http://127.0.0.1:5000")
        assertTrue(loopbackHttp.validateRoutingEndpoint().isSuccess)
    }

    @Test
    fun `rejects embedded credentials and query strings in base URL`() {
        val withCreds = ProviderPolicy(routingBaseUrl = "https://user:secret@routing.example.com")
        assertTrue(withCreds.validateRoutingEndpoint().errorOrNull() is RoutingError.ProviderPolicyViolation)

        val withQuery = ProviderPolicy(searchBaseUrl = "https://search.example.com?key=abc")
        assertTrue(withQuery.validateSearchEndpoint().errorOrNull() is RoutingError.ProviderPolicyViolation)
    }

    @Test
    fun `blocks uploading full GPX traces by enforcing endpoint-only waypoints`() {
        val policy = ProviderPolicy(routingBaseUrl = "https://routing.example.com")
        val a = GeoCoordinate(37.7749, -122.4194)
        val b = GeoCoordinate(37.7755, -122.4190)
        val c = GeoCoordinate(37.7760, -122.4180)

        assertTrue(policy.validateEndpointOnlyWaypoints(listOf(a, c)).isSuccess)
        val traceUpload = policy.validateEndpointOnlyWaypoints(listOf(a, b, c))
        assertTrue(traceUpload.errorOrNull() is RoutingError.ProviderPolicyViolation)
    }

    @Test
    fun `enforces default 5 MiB response size and 10 s timeout limits`() {
        val policy = ProviderPolicy(routingBaseUrl = "https://routing.example.com")
        assertEquals(5L * 1024L * 1024L, policy.maxResponseBytes)
        assertEquals(10_000L, policy.timeoutMillis)
        assertEquals(5.0, policy.maxSnapOffsetMeters)

        assertTrue(policy.validateResponseSize(contentLengthHeader = policy.maxResponseBytes).isSuccess)
        assertTrue(
            policy.validateResponseSize(contentLengthHeader = policy.maxResponseBytes + 1).errorOrNull()
                is RoutingError.ProviderPolicyViolation,
        )
    }
}
