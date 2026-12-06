package org.locationlab.androidemulator.routing

import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.GeoCoordinate
import java.util.Locale

/**
 * Deterministic, fixture-backed routing and place-search provider for offline CI and tests.
 * Never performs network I/O.
 */
class OfflineFixtureRoutingProvider(
    private val routeFixtures: List<RouteFixtureEntry> = emptyList(),
    private val placeFixtures: List<PlaceResult> = emptyList(),
    private val allowSyntheticGridFallback: Boolean = false,
    private val attribution: String = DEFAULT_ATTRIBUTION,
) : RoutingProvider, PlaceSearchProvider {

    data class RouteFixtureEntry(
        val predicate: (RouteRequest) -> Boolean,
        val response: (RouteRequest) -> RoutingResult<NormalizedRoute>,
    )

    override suspend fun route(request: RouteRequest): RoutingResult<NormalizedRoute> {
        val matched = routeFixtures.firstOrNull { it.predicate(request) }
        if (matched != null) {
            return matched.response(request)
        }
        if (!allowSyntheticGridFallback) {
            return RoutingResult.Failure(
                RoutingError.NoRouteFound("No offline fixture registered for ${request.routingProfile} route"),
            )
        }
        return RoutingResult.Success(buildDeterministicFixtureRoute(request))
    }

    override suspend fun search(request: PlaceSearchRequest): RoutingResult<List<PlaceResult>> {
        if (!request.explicitSubmit) {
            return RoutingResult.Failure(
                RoutingError.ProviderPolicyViolation("Place search requires explicit submit"),
            )
        }
        val needle = request.query.trim().lowercase(Locale.ROOT)
        val matches = placeFixtures.filter { place ->
            place.name.lowercase(Locale.ROOT).contains(needle) ||
                place.displayName.lowercase(Locale.ROOT).contains(needle) ||
                (place.address?.lowercase(Locale.ROOT)?.contains(needle) == true)
        }.take(request.limit)
        return RoutingResult.Success(matches)
    }

    private fun buildDeterministicFixtureRoute(request: RouteRequest): NormalizedRoute {
        val origin = GeoCoordinate(
            latitudeDegrees = request.origin.latitudeDegrees,
            longitudeDegrees = request.origin.longitudeDegrees,
            provenance = CoordinateProvenance.ROUTE_PROVIDER,
        )
        val destination = GeoCoordinate(
            latitudeDegrees = request.destination.latitudeDegrees,
            longitudeDegrees = request.destination.longitudeDegrees,
            provenance = CoordinateProvenance.ROUTE_PROVIDER,
        )
        // L-shaped two-segment fixture corridor with an explicit corner intersection.
        val corner = GeoCoordinate(
            latitudeDegrees = request.origin.latitudeDegrees,
            longitudeDegrees = request.destination.longitudeDegrees,
            provenance = CoordinateProvenance.ROUTE_PROVIDER,
        )
        val coords = if (
            GeoDistance.metersBetween(origin, corner) > 1.0 &&
            GeoDistance.metersBetween(corner, destination) > 1.0
        ) {
            listOf(origin, corner, destination)
        } else {
            val mid = GeoCoordinate(
                latitudeDegrees = (origin.latitudeDegrees + destination.latitudeDegrees) / 2.0,
                longitudeDegrees = (origin.longitudeDegrees + destination.longitudeDegrees) / 2.0,
                provenance = CoordinateProvenance.ROUTE_PROVIDER,
            )
            listOf(origin, mid, destination)
        }

        val speedMps = request.profile.defaults.defaultMaxSpeed.metersPerSecond.coerceAtLeast(1.0)
        val annotations = ArrayList<RouteAnnotation>(coords.size - 1)
        var totalDistance = 0.0
        var totalDuration = 0.0
        for (i in 0 until coords.size - 1) {
            val segDist = GeoDistance.metersBetween(coords[i], coords[i + 1])
            val segDur = segDist / speedMps
            totalDistance += segDist
            totalDuration += segDur
            annotations.add(
                RouteAnnotation(
                    segmentIndex = i,
                    distanceMeters = segDist,
                    durationSeconds = segDur,
                    estimatedTravelSpeedMps = speedMps,
                    knownSpeedLimitMps = null,
                ),
            )
        }

        val leg0Dist = annotations[0].distanceMeters
        val bearing0 = GeoDistance.initialBearingDegrees(coords[0], coords[1])
        val bearing1 = GeoDistance.initialBearingDegrees(coords[1], coords[2])

        val cornerIntersection = RouteIntersection(
            coordinate = coords[1],
            distanceAlongRouteMeters = leg0Dist,
            bearingsDegrees = listOf(bearing0.toInt(), bearing1.toInt(), (bearing0.toInt() + 180) % 360),
            entryFlags = listOf(false, true, true),
            inBearingIndex = 0,
            outBearingIndex = 1,
            eligibleForSyntheticTrafficStop = true,
        )

        val steps = listOf(
            RouteStep(
                index = 0,
                name = "Fixture Avenue",
                distanceMeters = leg0Dist,
                durationSeconds = annotations[0].durationSeconds,
                maneuverType = "depart",
                maneuverLocation = coords[0],
                bearingAfterDegrees = bearing0,
            ),
            RouteStep(
                index = 1,
                name = "Fixture Boulevard",
                distanceMeters = annotations[1].distanceMeters,
                durationSeconds = annotations[1].durationSeconds,
                maneuverType = "turn",
                maneuverModifier = "right",
                maneuverLocation = coords[1],
                bearingBeforeDegrees = bearing0,
                bearingAfterDegrees = bearing1,
                intersections = listOf(cornerIntersection),
            ),
            RouteStep(
                index = 2,
                name = "",
                distanceMeters = 0.0,
                durationSeconds = 0.0,
                maneuverType = "arrive",
                maneuverLocation = coords[2],
                bearingBeforeDegrees = bearing1,
            ),
        )

        return NormalizedRoute(
            coordinates = coords,
            totalDistanceMeters = totalDistance,
            totalDurationSeconds = totalDuration,
            steps = steps,
            annotations = annotations,
            intersectionCandidates = listOf(cornerIntersection),
            originSnap = SnapOffset(
                requested = request.origin,
                snapped = origin,
                offsetMeters = 0.0,
                modeledOffRoadConnector = false,
            ),
            destinationSnap = SnapOffset(
                requested = request.destination,
                snapped = destination,
                offsetMeters = 0.0,
                modeledOffRoadConnector = false,
            ),
            provenance = ProviderProvenance(
                providerId = PROVIDER_ID,
                endpointHost = "fixture://local",
                attribution = attribution,
                offlineFixture = true,
            ),
            generation = request.generation,
        )
    }

    companion object {
        const val PROVIDER_ID = "offline-fixture"
        const val DEFAULT_ATTRIBUTION = "Offline deterministic test fixture"
    }
}
