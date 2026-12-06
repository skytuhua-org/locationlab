package org.locationlab.androidemulator.routing

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.locationlab.androidemulator.domain.GeoCoordinate
import java.util.Locale

data class ProviderPolicy(
    val routingBaseUrl: String? = null,
    val searchBaseUrl: String? = null,
    val maxResponseBytes: Long = DEFAULT_MAX_RESPONSE_BYTES,
    val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    val maxSnapOffsetMeters: Double = DEFAULT_MAX_SNAP_OFFSET_METERS,
    val maxSearchResults: Int = DEFAULT_MAX_SEARCH_RESULTS,
    val maxWaypointsPerRequest: Int = DEFAULT_MAX_WAYPOINTS,
    val allowCleartextLoopbackOnly: Boolean = true,
    val blockedPublicDemoHosts: Set<String> = DEFAULT_BLOCKED_PUBLIC_DEMO_HOSTS,
    val userAgent: String = DEFAULT_USER_AGENT,
    val routingAttribution: String = DEFAULT_ROUTING_ATTRIBUTION,
    val searchAttribution: String = DEFAULT_SEARCH_ATTRIBUTION,
) {
    init {
        require(maxResponseBytes in 1L..MAX_ALLOWED_RESPONSE_BYTES) {
            "maxResponseBytes must be in 1..$MAX_ALLOWED_RESPONSE_BYTES"
        }
        require(timeoutMillis in 100L..MAX_ALLOWED_TIMEOUT_MILLIS) {
            "timeoutMillis must be in 100..$MAX_ALLOWED_TIMEOUT_MILLIS"
        }
        require(maxSnapOffsetMeters.isFinite() && maxSnapOffsetMeters in 0.0..MAX_CONFIGURABLE_SNAP_OFFSET_METERS) {
            "maxSnapOffsetMeters must be finite and within [0.0, $MAX_CONFIGURABLE_SNAP_OFFSET_METERS]"
        }
        require(maxSearchResults in 1..PlaceSearchRequest.MAX_LIMIT) {
            "maxSearchResults must be in 1..${PlaceSearchRequest.MAX_LIMIT}"
        }
        require(maxWaypointsPerRequest == DEFAULT_MAX_WAYPOINTS) {
            "Endpoint-only routing policy requires maxWaypointsPerRequest == $DEFAULT_MAX_WAYPOINTS"
        }
        require(userAgent.isNotBlank())
        require(routingAttribution.isNotBlank())
        require(searchAttribution.isNotBlank())
    }

    fun validateRoutingEndpoint(): RoutingResult<HttpUrl> =
        validateEndpoint(routingBaseUrl, "routingBaseUrl")

    fun validateSearchEndpoint(): RoutingResult<HttpUrl> =
        validateEndpoint(searchBaseUrl, "searchBaseUrl")

    fun validateEndpointOnlyWaypoints(waypoints: List<GeoCoordinate>): RoutingResult<Unit> {
        if (waypoints.size != DEFAULT_MAX_WAYPOINTS) {
            return RoutingResult.Failure(
                RoutingError.ProviderPolicyViolation(
                    "Routing requests may only include origin and destination endpoint coordinates " +
                        "(got ${waypoints.size}); uploading full GPX traces is prohibited",
                ),
            )
        }
        return RoutingResult.Success(Unit)
    }

    fun validateResponseSize(contentLengthHeader: Long?, actualBytes: Long? = null): RoutingResult<Unit> {
        if (contentLengthHeader != null && contentLengthHeader > maxResponseBytes) {
            return RoutingResult.Failure(
                RoutingError.ProviderPolicyViolation(
                    "Response Content-Length ($contentLengthHeader bytes) exceeds policy limit of $maxResponseBytes bytes",
                ),
            )
        }
        if (actualBytes != null && actualBytes > maxResponseBytes) {
            return RoutingResult.Failure(
                RoutingError.ProviderPolicyViolation(
                    "Response body ($actualBytes bytes) exceeds policy limit of $maxResponseBytes bytes",
                ),
            )
        }
        return RoutingResult.Success(Unit)
    }

    fun redactedHost(url: HttpUrl): String {
        val defaultPort = HttpUrl.defaultPort(url.scheme)
        return if (url.port == defaultPort) {
            "${url.scheme}://${url.host}"
        } else {
            "${url.scheme}://${url.host}:${url.port}"
        }
    }

    private fun validateEndpoint(rawUrl: String?, fieldName: String): RoutingResult<HttpUrl> {
        if (rawUrl.isNullOrBlank()) {
            return RoutingResult.Failure(
                RoutingError.ProviderPolicyViolation(
                    "$fieldName must be explicitly configured; no implicit public demo endpoint is allowed",
                ),
            )
        }
        val parsed = rawUrl.trim().toHttpUrlOrNull()
            ?: return RoutingResult.Failure(
                RoutingError.ProviderPolicyViolation("$fieldName is not a valid HTTP(S) URL"),
            )

        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            return RoutingResult.Failure(
                RoutingError.ProviderPolicyViolation("$fieldName must not embed credentials in the URL"),
            )
        }

        if (parsed.query != null || parsed.fragment != null) {
            return RoutingResult.Failure(
                RoutingError.ProviderPolicyViolation("$fieldName must be a clean base URL without query or fragment"),
            )
        }

        val normalizedHost = parsed.host.lowercase(Locale.ROOT)
        if (blockedPublicDemoHosts.any { it.lowercase(Locale.ROOT) == normalizedHost }) {
            return RoutingResult.Failure(
                RoutingError.ProviderPolicyViolation(
                    "$fieldName points to blocked public demo host '$normalizedHost'; configure a self-hosted or explicitly approved endpoint",
                ),
            )
        }

        if (parsed.scheme == "http" && allowCleartextLoopbackOnly && !isLoopbackHost(normalizedHost)) {
            return RoutingResult.Failure(
                RoutingError.ProviderPolicyViolation(
                    "$fieldName must use HTTPS for non-loopback host '$normalizedHost'",
                ),
            )
        }

        return RoutingResult.Success(parsed)
    }

    private fun isLoopbackHost(host: String): Boolean =
        host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]"

    companion object {
        const val DEFAULT_MAX_RESPONSE_BYTES: Long = 5L * 1024L * 1024L // 5 MiB
        const val MAX_ALLOWED_RESPONSE_BYTES: Long = 20L * 1024L * 1024L
        const val DEFAULT_TIMEOUT_MILLIS: Long = 10_000L // 10 s
        const val MAX_ALLOWED_TIMEOUT_MILLIS: Long = 60_000L
        const val DEFAULT_MAX_SNAP_OFFSET_METERS: Double = 5.0
        const val MAX_CONFIGURABLE_SNAP_OFFSET_METERS: Double = 250.0
        const val DEFAULT_MAX_SEARCH_RESULTS: Int = 10
        const val DEFAULT_MAX_WAYPOINTS: Int = 2
        const val DEFAULT_USER_AGENT: String = "LocationLab-AndroidEmulator/1.0"
        const val DEFAULT_ROUTING_ATTRIBUTION: String = "Route data via configured OSRM provider"
        const val DEFAULT_SEARCH_ATTRIBUTION: String = "Search data via configured Nominatim provider"

        val DEFAULT_BLOCKED_PUBLIC_DEMO_HOSTS: Set<String> = setOf(
            "router.project-osrm.org",
            "nominatim.openstreetmap.org",
        )
    }
}
