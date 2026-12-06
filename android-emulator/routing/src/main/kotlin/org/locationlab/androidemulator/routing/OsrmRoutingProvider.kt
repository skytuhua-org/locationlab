package org.locationlab.androidemulator.routing

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import kotlin.math.roundToInt

class OsrmRoutingProvider(
    private val policy: ProviderPolicy,
    private val httpClient: OkHttpClient = BoundedHttpClient.defaultClient(policy),
) : RoutingProvider {

    override suspend fun route(request: RouteRequest): RoutingResult<NormalizedRoute> {
        val baseUrl = when (val validated = policy.validateRoutingEndpoint()) {
            is RoutingResult.Success -> validated.value
            is RoutingResult.Failure -> return validated
        }

        val waypointCheck = policy.validateEndpointOnlyWaypoints(listOf(request.origin, request.destination))
        if (waypointCheck is RoutingResult.Failure) {
            return waypointCheck
        }

        val url = buildRouteUrl(baseUrl, request)
        val httpRequest = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", policy.userAgent)
            .get()
            .build()

        val response = when (val httpResult = BoundedHttpClient.execute(httpClient, httpRequest, policy)) {
            is RoutingResult.Success -> httpResult.value
            is RoutingResult.Failure -> return httpResult
        }

        val provenance = ProviderProvenance(
            providerId = PROVIDER_ID,
            endpointHost = policy.redactedHost(baseUrl),
            attribution = policy.routingAttribution,
            offlineFixture = false,
        )

        if (response.statusCode !in 200..299) {
            // OSRM returns HTTP 400 with code=NoRoute/NoSegment when no drivable route exists.
            if (response.statusCode == 400) {
                val normalized = RouteNormalizer.normalizeOsrmResponse(
                    request = request,
                    rawJson = response.bodyText,
                    provenance = provenance,
                    maxSnapOffsetMeters = policy.maxSnapOffsetMeters,
                )
                if (normalized is RoutingResult.Failure && normalized.error is RoutingError.NoRouteFound) {
                    return normalized
                }
            }
            return RoutingResult.Failure(
                RoutingError.InvalidResponse(
                    reason = "OSRM endpoint returned HTTP ${response.statusCode}",
                    httpStatus = response.statusCode,
                ),
            )
        }

        return RouteNormalizer.normalizeOsrmResponse(
            request = request,
            rawJson = response.bodyText,
            provenance = provenance,
            maxSnapOffsetMeters = policy.maxSnapOffsetMeters,
        )
    }

    internal fun buildRouteUrl(baseUrl: HttpUrl, request: RouteRequest): HttpUrl {
        val profileSegment = request.routingProfile.osrmProfileName
        val coordinatesSegment = String.format(
            Locale.US,
            "%.6f,%.6f;%.6f,%.6f",
            request.origin.longitudeDegrees,
            request.origin.latitudeDegrees,
            request.destination.longitudeDegrees,
            request.destination.latitudeDegrees,
        )

        val builder = baseUrl.newBuilder()
            .addPathSegment("route")
            .addPathSegment("v1")
            .addPathSegment(profileSegment)
            .addPathSegment(coordinatesSegment)
            .addQueryParameter("steps", "true")
            .addQueryParameter("geometries", "geojson")
            .addQueryParameter("overview", "full")
            .addQueryParameter("annotations", "true")

        request.approachHeadingDegrees?.let { heading ->
            val normalizedHeading = ((heading.roundToInt() % 360) + 360) % 360
            builder.addQueryParameter("bearings", "$normalizedHeading,$DEFAULT_BEARING_TOLERANCE_DEGREES;")
        }

        return builder.build()
    }

    companion object {
        const val PROVIDER_ID = "osrm"
        const val DEFAULT_BEARING_TOLERANCE_DEGREES = 45
    }
}
