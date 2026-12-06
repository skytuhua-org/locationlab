package org.locationlab.androidemulator.routing

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.locationlab.androidemulator.domain.AltitudeDatum
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.UnitConversions
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

object GeoDistance {
    private const val EARTH_MEAN_RADIUS_METERS = 6_371_008.8

    fun metersBetween(a: GeoCoordinate, b: GeoCoordinate): Double {
        val lat1 = Math.toRadians(a.latitudeDegrees)
        val lat2 = Math.toRadians(b.latitudeDegrees)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.longitudeDegrees - a.longitudeDegrees)
        val sinHalfLat = sin(dLat / 2.0)
        val sinHalfLon = sin(dLon / 2.0)
        val h = sinHalfLat * sinHalfLat + cos(lat1) * cos(lat2) * sinHalfLon * sinHalfLon
        return 2.0 * EARTH_MEAN_RADIUS_METERS * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    fun initialBearingDegrees(from: GeoCoordinate, to: GeoCoordinate): Double {
        val lat1 = Math.toRadians(from.latitudeDegrees)
        val lat2 = Math.toRadians(to.latitudeDegrees)
        val dLon = Math.toRadians(to.longitudeDegrees - from.longitudeDegrees)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        val deg = Math.toDegrees(atan2(y, x))
        return ((deg % 360.0) + 360.0) % 360.0
    }
}

object RouteNormalizer {
    private const val MPS_PER_MPH = 0.44704

    private val strictJson = Json {
        ignoreUnknownKeys = true
        isLenient = false
        explicitNulls = false
    }

    /**
     * Single coordinate-conversion boundary from provider GeoJSON `[lon, lat]` (or `[lon, lat, alt]`)
     * into validated WGS84 [GeoCoordinate] in `(latitude, longitude)` order.
     */
    fun normalizeLonLat(
        lonLat: List<Double>,
        provenance: CoordinateProvenance = CoordinateProvenance.ROUTE_PROVIDER,
    ): RoutingResult<GeoCoordinate> {
        if (lonLat.size !in 2..3) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse("GeoJSON coordinate must have 2 or 3 elements, got ${lonLat.size}"),
            )
        }
        val lon = lonLat[0]
        val lat = lonLat[1]
        val alt = lonLat.getOrNull(2)
        if (!lat.isFinite() || !lon.isFinite()) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse("Coordinate contains non-finite value (lat=$lat, lon=$lon)"),
            )
        }
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse("Coordinate out of WGS84 bounds (lat=$lat, lon=$lon)"),
            )
        }
        if (alt != null && !alt.isFinite()) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse("Coordinate altitude is non-finite"),
            )
        }
        val datum = if (alt != null) AltitudeDatum.WGS84_ELLIPSOID else AltitudeDatum.UNKNOWN
        val coord = GeoCoordinate.orNull(
            latitudeDegrees = lat,
            longitudeDegrees = lon,
            altitudeMeters = alt,
            altitudeDatum = datum,
            provenance = provenance,
        ) ?: return RoutingResult.Failure(
            RoutingError.InvalidResponse("Failed to construct validated GeoCoordinate"),
        )
        return RoutingResult.Success(coord)
    }

    fun normalizeOsrmResponse(
        request: RouteRequest,
        rawJson: String,
        provenance: ProviderProvenance,
        maxSnapOffsetMeters: Double = ProviderPolicy.DEFAULT_MAX_SNAP_OFFSET_METERS,
    ): RoutingResult<NormalizedRoute> {
        val response = try {
            strictJson.decodeFromString<OsrmRouteResponseDto>(rawJson)
        } catch (e: SerializationException) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse("Malformed OSRM JSON: ${e.message}"),
            )
        } catch (e: IllegalArgumentException) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse("Invalid OSRM payload: ${e.message}"),
            )
        }

        val code = response.code ?: return RoutingResult.Failure(
            RoutingError.InvalidResponse("Missing OSRM response code"),
        )
        if (code == "NoRoute" || code == "NoSegment") {
            return RoutingResult.Failure(
                RoutingError.NoRouteFound(response.message ?: "OSRM returned $code"),
            )
        }
        if (code != "Ok") {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse("Unexpected OSRM code '$code': ${response.message ?: "no detail"}"),
            )
        }

        val routes = response.routes
        if (routes.isNullOrEmpty()) {
            return RoutingResult.Failure(RoutingError.NoRouteFound("OSRM returned empty routes array"))
        }
        val primary = routes.first()

        val geometry = primary.geometry ?: return RoutingResult.Failure(
            RoutingError.InvalidResponse("OSRM route missing geometry"),
        )
        if (geometry.type != "LineString") {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse("Expected GeoJSON LineString geometry, got '${geometry.type}'"),
            )
        }
        val rawCoords = geometry.coordinates
        if (rawCoords.size < 2) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse("Route geometry must contain at least 2 coordinates"),
            )
        }

        val coordinates = ArrayList<GeoCoordinate>(rawCoords.size)
        for (raw in rawCoords) {
            when (val converted = normalizeLonLat(raw, CoordinateProvenance.ROUTE_PROVIDER)) {
                is RoutingResult.Success -> coordinates.add(converted.value)
                is RoutingResult.Failure -> return converted
            }
        }

        val totalDistance = primary.distance
        val totalDuration = primary.duration
        if (totalDistance == null || !totalDistance.isFinite() || totalDistance < 0.0) {
            return RoutingResult.Failure(RoutingError.InvalidResponse("Invalid route total distance"))
        }
        if (totalDuration == null || !totalDuration.isFinite() || totalDuration < 0.0) {
            return RoutingResult.Failure(RoutingError.InvalidResponse("Invalid route total duration"))
        }

        val waypoints = response.waypoints
        if (waypoints == null || waypoints.size < 2) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse("OSRM response must include origin and destination waypoints"),
            )
        }

        val originSnap = when (
            val snap = normalizeSnapOffset(
                endpoint = EndpointKind.ORIGIN,
                requested = request.origin,
                waypoint = waypoints.first(),
                maxSnapOffsetMeters = maxSnapOffsetMeters,
            )
        ) {
            is RoutingResult.Success -> snap.value
            is RoutingResult.Failure -> return snap
        }

        val destinationSnap = when (
            val snap = normalizeSnapOffset(
                endpoint = EndpointKind.DESTINATION,
                requested = request.destination,
                waypoint = waypoints.last(),
                maxSnapOffsetMeters = maxSnapOffsetMeters,
            )
        ) {
            is RoutingResult.Success -> snap.value
            is RoutingResult.Failure -> return snap
        }

        val legs = primary.legs ?: emptyList()
        val segmentCount = coordinates.size - 1

        val annotations = when (val result = normalizeAnnotations(legs, segmentCount)) {
            is RoutingResult.Success -> result.value
            is RoutingResult.Failure -> return result
        }

        val (steps, intersections) = when (val result = normalizeStepsAndIntersections(legs)) {
            is RoutingResult.Success -> result.value
            is RoutingResult.Failure -> return result
        }

        return RoutingResult.Success(
            NormalizedRoute(
                coordinates = coordinates,
                totalDistanceMeters = totalDistance,
                totalDurationSeconds = totalDuration,
                steps = steps,
                annotations = annotations,
                intersectionCandidates = intersections,
                originSnap = originSnap,
                destinationSnap = destinationSnap,
                provenance = provenance,
                generation = request.generation,
            ),
        )
    }

    private fun normalizeSnapOffset(
        endpoint: EndpointKind,
        requested: GeoCoordinate,
        waypoint: OsrmWaypointDto,
        maxSnapOffsetMeters: Double,
    ): RoutingResult<SnapOffset> {
        val rawLoc = waypoint.location ?: return RoutingResult.Failure(
            RoutingError.InvalidResponse("Waypoint for $endpoint missing location"),
        )
        val snapped = when (val converted = normalizeLonLat(rawLoc, CoordinateProvenance.ROUTE_PROVIDER)) {
            is RoutingResult.Success -> converted.value
            is RoutingResult.Failure -> return converted
        }
        val reportedDistance = waypoint.distance
        if (reportedDistance != null && (!reportedDistance.isFinite() || reportedDistance < 0.0)) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse("Waypoint for $endpoint has invalid snap distance: $reportedDistance"),
            )
        }
        val geodesicOffset = GeoDistance.metersBetween(requested, snapped)
        val effectiveOffset = if (reportedDistance != null) max(geodesicOffset, reportedDistance) else geodesicOffset
        if (effectiveOffset > maxSnapOffsetMeters) {
            return RoutingResult.Failure(
                RoutingError.SnapOffsetExceeded(
                    endpoint = endpoint,
                    offsetMeters = effectiveOffset,
                    maxAllowedMeters = maxSnapOffsetMeters,
                ),
            )
        }
        return RoutingResult.Success(
            SnapOffset(
                requested = requested,
                snapped = snapped,
                offsetMeters = effectiveOffset,
                modeledOffRoadConnector = effectiveOffset > 0.0,
            ),
        )
    }

    private fun normalizeAnnotations(
        legs: List<OsrmLegDto>,
        expectedSegmentCount: Int,
    ): RoutingResult<List<RouteAnnotation>> {
        val hasAnyAnnotation = legs.any { it.annotation != null }
        if (!hasAnyAnnotation) {
            return RoutingResult.Success(emptyList())
        }

        val allDistances = ArrayList<Double>()
        val allDurations = ArrayList<Double>()
        val allSpeeds = ArrayList<Double>()
        val allMaxSpeeds = ArrayList<OsrmMaxSpeedDto>()

        var sawDistance = false
        var sawDuration = false
        var sawSpeed = false
        var sawMaxSpeed = false

        for (leg in legs) {
            val ann = leg.annotation ?: continue
            ann.distance?.let {
                sawDistance = true
                allDistances.addAll(it)
            }
            ann.duration?.let {
                sawDuration = true
                allDurations.addAll(it)
            }
            ann.speed?.let {
                sawSpeed = true
                allSpeeds.addAll(it)
            }
            ann.maxspeed?.let {
                sawMaxSpeed = true
                allMaxSpeeds.addAll(it)
            }
        }

        if (!sawDistance && !sawDuration && !sawSpeed && !sawMaxSpeed) {
            return RoutingResult.Success(emptyList())
        }

        if (sawDistance && allDistances.size != expectedSegmentCount) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse(
                    "Annotation distance length (${allDistances.size}) does not match segment count ($expectedSegmentCount)",
                ),
            )
        }
        if (sawDuration && allDurations.size != expectedSegmentCount) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse(
                    "Annotation duration length (${allDurations.size}) does not match segment count ($expectedSegmentCount)",
                ),
            )
        }
        if (sawSpeed && allSpeeds.size != expectedSegmentCount) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse(
                    "Annotation speed length (${allSpeeds.size}) does not match segment count ($expectedSegmentCount)",
                ),
            )
        }
        if (sawMaxSpeed && allMaxSpeeds.size != expectedSegmentCount) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse(
                    "Annotation maxspeed length (${allMaxSpeeds.size}) does not match segment count ($expectedSegmentCount)",
                ),
            )
        }

        val result = ArrayList<RouteAnnotation>(expectedSegmentCount)
        for (i in 0 until expectedSegmentCount) {
            val dist = if (sawDistance) allDistances[i] else 0.0
            val dur = if (sawDuration) allDurations[i] else 0.0
            if (!dist.isFinite() || dist < 0.0) {
                return RoutingResult.Failure(
                    RoutingError.InvalidResponse("Invalid annotation distance at segment $i: $dist"),
                )
            }
            if (!dur.isFinite() || dur < 0.0) {
                return RoutingResult.Failure(
                    RoutingError.InvalidResponse("Invalid annotation duration at segment $i: $dur"),
                )
            }

            val estimatedSpeed: Double? = when {
                sawSpeed -> {
                    val s = allSpeeds[i]
                    if (!s.isFinite() || s < 0.0) {
                        return RoutingResult.Failure(
                            RoutingError.InvalidResponse("Invalid annotation speed at segment $i: $s"),
                        )
                    }
                    s
                }
                sawDistance && sawDuration && dur > 0.0 -> dist / dur
                else -> null
            }

            // Strictly separate: knownSpeedLimitMps comes ONLY from explicit maxspeed, never from estimated speed.
            val knownLimit: Double? = if (sawMaxSpeed) {
                when (val parsed = parseMaxSpeedMps(allMaxSpeeds[i], i)) {
                    is RoutingResult.Success -> parsed.value
                    is RoutingResult.Failure -> return parsed
                }
            } else {
                null
            }

            result.add(
                RouteAnnotation(
                    segmentIndex = i,
                    distanceMeters = dist,
                    durationSeconds = dur,
                    estimatedTravelSpeedMps = estimatedSpeed,
                    knownSpeedLimitMps = knownLimit,
                ),
            )
        }
        return RoutingResult.Success(result)
    }

    private fun parseMaxSpeedMps(dto: OsrmMaxSpeedDto, segmentIndex: Int): RoutingResult<Double?> {
        if (dto.unknown == true || dto.none == true || dto.speed == null) {
            return RoutingResult.Success(null)
        }
        val rawSpeed = dto.speed
        if (!rawSpeed.isFinite() || rawSpeed <= 0.0) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse("Invalid maxspeed value at segment $segmentIndex: $rawSpeed"),
            )
        }
        val mps = when (dto.unit?.lowercase()) {
            null, "km/h", "kph" -> UnitConversions.kmhToMps(rawSpeed)
            "mph" -> rawSpeed * MPS_PER_MPH
            else -> return RoutingResult.Failure(
                RoutingError.InvalidResponse("Unsupported maxspeed unit '${dto.unit}' at segment $segmentIndex"),
            )
        }
        return RoutingResult.Success(mps)
    }

    private fun normalizeStepsAndIntersections(
        legs: List<OsrmLegDto>,
    ): RoutingResult<Pair<List<RouteStep>, List<RouteIntersection>>> {
        val steps = ArrayList<RouteStep>()
        val eligibleIntersections = ArrayList<RouteIntersection>()
        var cumulativeDistanceMeters = 0.0
        var stepIndex = 0

        for (leg in legs) {
            val rawSteps = leg.steps ?: continue
            for (rawStep in rawSteps) {
                val dist = rawStep.distance ?: 0.0
                val dur = rawStep.duration ?: 0.0
                if (!dist.isFinite() || dist < 0.0 || !dur.isFinite() || dur < 0.0) {
                    return RoutingResult.Failure(
                        RoutingError.InvalidResponse("Step $stepIndex has invalid distance/duration"),
                    )
                }
                val maneuver = rawStep.maneuver ?: return RoutingResult.Failure(
                    RoutingError.InvalidResponse("Step $stepIndex missing maneuver"),
                )
                val maneuverType = maneuver.type?.takeIf { it.isNotBlank() } ?: return RoutingResult.Failure(
                    RoutingError.InvalidResponse("Step $stepIndex missing maneuver type"),
                )
                val rawManeuverLoc = maneuver.location ?: return RoutingResult.Failure(
                    RoutingError.InvalidResponse("Step $stepIndex missing maneuver location"),
                )
                val maneuverCoord = when (val converted = normalizeLonLat(rawManeuverLoc, CoordinateProvenance.ROUTE_PROVIDER)) {
                    is RoutingResult.Success -> converted.value
                    is RoutingResult.Failure -> return converted
                }

                val isTurnManeuver = maneuverType in TURN_MANEUVER_TYPES
                val stepIntersections = ArrayList<RouteIntersection>()
                val rawIntersections = rawStep.intersections ?: emptyList()
                var lastCoord = maneuverCoord
                var distWithinStep = 0.0

                for ((ixIdx, rawIx) in rawIntersections.withIndex()) {
                    val rawIxLoc = rawIx.location ?: return RoutingResult.Failure(
                        RoutingError.InvalidResponse("Intersection missing location in step $stepIndex"),
                    )
                    val ixCoord = when (val converted = normalizeLonLat(rawIxLoc, CoordinateProvenance.ROUTE_PROVIDER)) {
                        is RoutingResult.Success -> converted.value
                        is RoutingResult.Failure -> return converted
                    }
                    if (ixIdx > 0) {
                        distWithinStep += GeoDistance.metersBetween(lastCoord, ixCoord)
                    }
                    lastCoord = ixCoord

                    val bearings = rawIx.bearings ?: emptyList()
                    val entry = rawIx.entry ?: emptyList()
                    if (entry.isNotEmpty() && entry.size != bearings.size) {
                        return RoutingResult.Failure(
                            RoutingError.InvalidResponse(
                                "Intersection entry flags length (${entry.size}) != bearings length (${bearings.size}) in step $stepIndex",
                            ),
                        )
                    }

                    val distAlongRoute = cumulativeDistanceMeters + distWithinStep.coerceAtMost(dist)
                    val isJunction = bearings.size >= 3
                    val eligible = isJunction || (ixIdx == 0 && isTurnManeuver)

                    val normalizedIx = RouteIntersection(
                        coordinate = ixCoord,
                        distanceAlongRouteMeters = distAlongRoute,
                        bearingsDegrees = bearings,
                        entryFlags = entry,
                        inBearingIndex = rawIx.inIndex,
                        outBearingIndex = rawIx.outIndex,
                        eligibleForSyntheticTrafficStop = eligible,
                    )
                    stepIntersections.add(normalizedIx)
                    if (eligible) {
                        eligibleIntersections.add(normalizedIx)
                    }
                }

                steps.add(
                    RouteStep(
                        index = stepIndex,
                        name = rawStep.name ?: "",
                        distanceMeters = dist,
                        durationSeconds = dur,
                        maneuverType = maneuverType,
                        maneuverModifier = maneuver.modifier,
                        maneuverLocation = maneuverCoord,
                        bearingBeforeDegrees = maneuver.bearingBefore,
                        bearingAfterDegrees = maneuver.bearingAfter,
                        intersections = stepIntersections,
                    ),
                )
                cumulativeDistanceMeters += dist
                stepIndex += 1
            }
        }
        return RoutingResult.Success(steps to eligibleIntersections)
    }

    private val TURN_MANEUVER_TYPES = setOf(
        "turn",
        "end of road",
        "fork",
        "roundabout",
        "rotary",
        "roundabout turn",
        "merge",
        "on ramp",
        "off ramp",
    )
}

@Serializable
internal data class OsrmRouteResponseDto(
    val code: String? = null,
    val message: String? = null,
    val routes: List<OsrmRouteDto>? = null,
    val waypoints: List<OsrmWaypointDto>? = null,
)

@Serializable
internal data class OsrmRouteDto(
    val distance: Double? = null,
    val duration: Double? = null,
    val geometry: OsrmGeometryDto? = null,
    val legs: List<OsrmLegDto>? = null,
)

@Serializable
internal data class OsrmGeometryDto(
    val type: String? = null,
    val coordinates: List<List<Double>> = emptyList(),
)

@Serializable
internal data class OsrmWaypointDto(
    val distance: Double? = null,
    val name: String? = null,
    val location: List<Double>? = null,
)

@Serializable
internal data class OsrmLegDto(
    val distance: Double? = null,
    val duration: Double? = null,
    val steps: List<OsrmStepDto>? = null,
    val annotation: OsrmAnnotationDto? = null,
)

@Serializable
internal data class OsrmAnnotationDto(
    val distance: List<Double>? = null,
    val duration: List<Double>? = null,
    val speed: List<Double>? = null,
    val maxspeed: List<OsrmMaxSpeedDto>? = null,
)

@Serializable
internal data class OsrmMaxSpeedDto(
    val speed: Double? = null,
    val unit: String? = null,
    val unknown: Boolean? = null,
    val none: Boolean? = null,
)

@Serializable
internal data class OsrmStepDto(
    val distance: Double? = null,
    val duration: Double? = null,
    val name: String? = null,
    val maneuver: OsrmManeuverDto? = null,
    val intersections: List<OsrmIntersectionDto>? = null,
)

@Serializable
internal data class OsrmManeuverDto(
    val type: String? = null,
    val modifier: String? = null,
    val location: List<Double>? = null,
    @SerialName("bearing_before")
    val bearingBefore: Double? = null,
    @SerialName("bearing_after")
    val bearingAfter: Double? = null,
)

@Serializable
internal data class OsrmIntersectionDto(
    val location: List<Double>? = null,
    val bearings: List<Int>? = null,
    val entry: List<Boolean>? = null,
    @SerialName("in")
    val inIndex: Int? = null,
    @SerialName("out")
    val outIndex: Int? = null,
)
