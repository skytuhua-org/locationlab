package org.locationlab.androidemulator.routing

import kotlinx.serialization.Serializable
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.MotionProfile

@Serializable
enum class RoutingProfile(val osrmProfileName: String) {
    DRIVING("driving"),
    CYCLING("cycling"),
    FOOT("foot"),
    ;

    companion object {
        fun fromMotionProfile(profile: MotionProfile): RoutingProfile = when (profile) {
            MotionProfile.CAR -> DRIVING
            MotionProfile.BIKE -> CYCLING
            MotionProfile.WALKING, MotionProfile.RUNNING -> FOOT
            MotionProfile.STATIONARY -> throw IllegalArgumentException(
                "STATIONARY motion profile cannot be mapped to a road routing profile",
            )
        }
    }
}

@Serializable
enum class EndpointKind {
    ORIGIN,
    DESTINATION,
}

@Serializable
data class RouteRequest(
    val origin: GeoCoordinate,
    val destination: GeoCoordinate,
    val profile: MotionProfile,
    val approachHeadingDegrees: Double? = null,
    val generation: Long = 0L,
    val requestId: String? = null,
) {
    init {
        require(profile.isMoving) { "RouteRequest requires a moving MotionProfile" }
        require(generation >= 0L) { "generation must be non-negative" }
        if (approachHeadingDegrees != null) {
            require(approachHeadingDegrees.isFinite() && approachHeadingDegrees in 0.0..360.0) {
                "approachHeadingDegrees must be finite and within [0.0, 360.0]"
            }
        }
    }

    val routingProfile: RoutingProfile
        get() = RoutingProfile.fromMotionProfile(profile)
}

@Serializable
data class SnapOffset(
    val requested: GeoCoordinate,
    val snapped: GeoCoordinate,
    val offsetMeters: Double,
    val modeledOffRoadConnector: Boolean,
) {
    init {
        require(offsetMeters.isFinite() && offsetMeters >= 0.0) {
            "offsetMeters must be finite and non-negative"
        }
    }
}

/**
 * Per-segment route annotation.
 *
 * [estimatedTravelSpeedMps] is a travel-time estimate (e.g. OSRM annotation speed) and is NOT a
 * posted legal speed limit. [knownSpeedLimitMps] is strictly separate and populated only when the
 * provider supplies an explicit posted speed limit.
 */
@Serializable
data class RouteAnnotation(
    val segmentIndex: Int,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val estimatedTravelSpeedMps: Double? = null,
    val knownSpeedLimitMps: Double? = null,
) {
    init {
        require(segmentIndex >= 0)
        require(distanceMeters.isFinite() && distanceMeters >= 0.0)
        require(durationSeconds.isFinite() && durationSeconds >= 0.0)
        require(estimatedTravelSpeedMps == null || (estimatedTravelSpeedMps.isFinite() && estimatedTravelSpeedMps >= 0.0))
        require(knownSpeedLimitMps == null || (knownSpeedLimitMps.isFinite() && knownSpeedLimitMps > 0.0))
    }

    val isSpeedLimitKnown: Boolean
        get() = knownSpeedLimitMps != null
}

@Serializable
data class RouteIntersection(
    val coordinate: GeoCoordinate,
    val distanceAlongRouteMeters: Double,
    val bearingsDegrees: List<Int> = emptyList(),
    val entryFlags: List<Boolean> = emptyList(),
    val inBearingIndex: Int? = null,
    val outBearingIndex: Int? = null,
    val eligibleForSyntheticTrafficStop: Boolean = false,
) {
    init {
        require(distanceAlongRouteMeters.isFinite() && distanceAlongRouteMeters >= 0.0)
        require(entryFlags.isEmpty() || entryFlags.size == bearingsDegrees.size) {
            "entryFlags length must match bearingsDegrees length when present"
        }
    }
}

@Serializable
data class RouteStep(
    val index: Int,
    val name: String,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val maneuverType: String,
    val maneuverModifier: String? = null,
    val maneuverLocation: GeoCoordinate,
    val bearingBeforeDegrees: Double? = null,
    val bearingAfterDegrees: Double? = null,
    val intersections: List<RouteIntersection> = emptyList(),
) {
    init {
        require(index >= 0)
        require(distanceMeters.isFinite() && distanceMeters >= 0.0)
        require(durationSeconds.isFinite() && durationSeconds >= 0.0)
        require(maneuverType.isNotBlank())
        require(bearingBeforeDegrees == null || bearingBeforeDegrees.isFinite())
        require(bearingAfterDegrees == null || bearingAfterDegrees.isFinite())
    }
}

@Serializable
data class ProviderProvenance(
    val providerId: String,
    val endpointHost: String,
    val attribution: String,
    val offlineFixture: Boolean = false,
) {
    init {
        require(providerId.isNotBlank())
        require(endpointHost.isNotBlank())
        require(attribution.isNotBlank())
    }
}

@Serializable
data class NormalizedRoute(
    val coordinates: List<GeoCoordinate>,
    val totalDistanceMeters: Double,
    val totalDurationSeconds: Double,
    val steps: List<RouteStep>,
    val annotations: List<RouteAnnotation>,
    val intersectionCandidates: List<RouteIntersection>,
    val originSnap: SnapOffset,
    val destinationSnap: SnapOffset,
    val provenance: ProviderProvenance,
    val generation: Long = 0L,
) {
    init {
        require(coordinates.size >= 2) { "NormalizedRoute requires at least 2 coordinates" }
        require(totalDistanceMeters.isFinite() && totalDistanceMeters >= 0.0)
        require(totalDurationSeconds.isFinite() && totalDurationSeconds >= 0.0)
        require(annotations.isEmpty() || annotations.size == coordinates.size - 1) {
            "annotations size (${annotations.size}) must be empty or equal to segment count (${coordinates.size - 1})"
        }
        require(generation >= 0L)
    }

    val hasModeledEndpointConnector: Boolean
        get() = originSnap.modeledOffRoadConnector || destinationSnap.modeledOffRoadConnector
}

@Serializable
data class PlaceSearchRequest(
    val query: String,
    val near: GeoCoordinate? = null,
    val limit: Int = DEFAULT_LIMIT,
    val generation: Long = 0L,
    val explicitSubmit: Boolean = true,
) {
    init {
        require(query.isNotBlank() && query.length <= MAX_QUERY_LENGTH) {
            "query must be non-blank and at most $MAX_QUERY_LENGTH characters"
        }
        require(limit in 1..MAX_LIMIT) { "limit must be in 1..$MAX_LIMIT" }
        require(generation >= 0L)
    }

    companion object {
        const val DEFAULT_LIMIT = 10
        const val MAX_LIMIT = 20
        const val MAX_QUERY_LENGTH = 256
    }
}

@Serializable
data class PlaceResult(
    val name: String,
    val displayName: String,
    val coordinate: GeoCoordinate,
    val address: String? = null,
    val category: String? = null,
    val placeId: String? = null,
    val attribution: String,
) {
    init {
        require(name.isNotBlank())
        require(displayName.isNotBlank())
        require(attribution.isNotBlank())
    }
}

sealed interface RoutingError {
    val message: String

    data class Offline(val detail: String) : RoutingError {
        override val message: String get() = "Offline: $detail"
    }

    data class ProviderPolicyViolation(val reason: String) : RoutingError {
        override val message: String get() = "Provider policy violation: $reason"
    }

    data class InvalidResponse(val reason: String, val httpStatus: Int? = null) : RoutingError {
        override val message: String
            get() = if (httpStatus != null) "Invalid response (HTTP $httpStatus): $reason" else "Invalid response: $reason"
    }

    data class SnapOffsetExceeded(
        val endpoint: EndpointKind,
        val offsetMeters: Double,
        val maxAllowedMeters: Double,
    ) : RoutingError {
        override val message: String
            get() = "$endpoint snap offset ${"%.2f".format(offsetMeters)} m exceeds maximum allowed ${"%.2f".format(maxAllowedMeters)} m"
    }

    data class NoRouteFound(val reason: String) : RoutingError {
        override val message: String get() = "No route found: $reason"
    }

    data class Cancelled(
        val reason: String = "Request cancelled",
        val staleGeneration: Boolean = false,
    ) : RoutingError {
        override val message: String get() = reason
    }

    data class Timeout(val timeoutMillis: Long, val detail: String) : RoutingError {
        override val message: String get() = "Timeout after ${timeoutMillis}ms: $detail"
    }
}

sealed interface RoutingResult<out T> {
    data class Success<T>(val value: T) : RoutingResult<T>
    data class Failure(val error: RoutingError) : RoutingResult<Nothing>

    val isSuccess: Boolean
        get() = this is Success

    val isFailure: Boolean
        get() = this is Failure

    fun getOrNull(): T? = when (this) {
        is Success -> value
        is Failure -> null
    }

    fun errorOrNull(): RoutingError? = when (this) {
        is Success -> null
        is Failure -> error
    }
}
