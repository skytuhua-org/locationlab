package org.locationlab.androidemulator.routing

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.ReturnTarget
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

sealed interface ConnectorPlan {
    val generation: Long

    data class CoalescedZeroDistance(
        val coordinate: GeoCoordinate,
        val distanceMeters: Double,
        override val generation: Long,
    ) : ConnectorPlan

    data class Routed(
        val route: NormalizedRoute,
    ) : ConnectorPlan {
        override val generation: Long get() = route.generation
    }
}

data class DriveBackAnchor(
    val coordinate: GeoCoordinate,
    val incomingHeadingDegrees: Double,
    val generation: Long,
) {
    init {
        require(incomingHeadingDegrees.isFinite() && incomingHeadingDegrees in 0.0..360.0) {
            "incomingHeadingDegrees must be finite and in [0.0, 360.0]"
        }
        require(generation >= 0L)
    }
}

/**
 * High-level cancellable route orchestrator for Drive, To Start, Return, and Drive Back.
 *
 * Tracks the active request generation so superseded in-flight requests are cancelled and stale
 * generations are rejected without snapping to stale origins or falling back to straight lines.
 */
class ConnectorRoutePlanner(
    private val routingProvider: RoutingProvider,
    private val zeroDistanceThresholdMeters: Double = DEFAULT_ZERO_DISTANCE_THRESHOLD_METERS,
) {
    private val latestGeneration = AtomicLong(-1L)
    private val activeCallLock = Any()
    private val activeJob = AtomicReference<Job?>(null)

    init {
        require(zeroDistanceThresholdMeters.isFinite() && zeroDistanceThresholdMeters >= 0.0)
    }

    fun cancelActive(reason: String = "Cancelled by caller") {
        synchronized(activeCallLock) {
            activeJob.getAndSet(null)?.cancel(CancellationException(reason))
        }
    }

    suspend fun planDrive(
        origin: GeoCoordinate,
        destination: GeoCoordinate,
        profile: MotionProfile,
        generation: Long,
        approachHeadingDegrees: Double? = null,
    ): RoutingResult<NormalizedRoute> {
        val guard = beginGeneration(generation)
        if (guard is RoutingResult.Failure) return guard

        val request = RouteRequest(
            origin = origin,
            destination = destination,
            profile = profile,
            approachHeadingDegrees = approachHeadingDegrees,
            generation = generation,
        )
        return executeTracked(generation) {
            routingProvider.route(request)
        }
    }

    suspend fun planToStart(
        currentLocation: GeoCoordinate,
        gpxStart: GeoCoordinate,
        profile: MotionProfile,
        generation: Long,
        approachHeadingDegrees: Double? = null,
    ): RoutingResult<ConnectorPlan> {
        val guard = beginGeneration(generation)
        if (guard is RoutingResult.Failure) return guard

        val separation = GeoDistance.metersBetween(currentLocation, gpxStart)
        if (separation <= zeroDistanceThresholdMeters) {
            return checkGenerationStillCurrent(generation)
                ?: RoutingResult.Success(
                    ConnectorPlan.CoalescedZeroDistance(
                        coordinate = gpxStart,
                        distanceMeters = separation,
                        generation = generation,
                    ),
                )
        }

        val request = RouteRequest(
            origin = currentLocation,
            destination = gpxStart,
            profile = profile,
            approachHeadingDegrees = approachHeadingDegrees,
            generation = generation,
        )
        return when (val routed = executeTracked(generation) { routingProvider.route(request) }) {
            is RoutingResult.Success -> RoutingResult.Success(ConnectorPlan.Routed(routed.value))
            is RoutingResult.Failure -> routed
        }
    }

    suspend fun planReturn(
        gpxEnd: GeoCoordinate,
        returnTarget: ReturnTarget,
        startingLocation: GeoCoordinate,
        gpxStart: GeoCoordinate,
        profile: MotionProfile,
        generation: Long,
        approachHeadingDegrees: Double? = null,
    ): RoutingResult<ConnectorPlan> {
        val guard = beginGeneration(generation)
        if (guard is RoutingResult.Failure) return guard

        val destination = when (returnTarget) {
            ReturnTarget.STARTING_LOCATION -> startingLocation
            ReturnTarget.GPX_START -> gpxStart
        }

        val separation = GeoDistance.metersBetween(gpxEnd, destination)
        if (separation <= zeroDistanceThresholdMeters) {
            return checkGenerationStillCurrent(generation)
                ?: RoutingResult.Success(
                    ConnectorPlan.CoalescedZeroDistance(
                        coordinate = destination,
                        distanceMeters = separation,
                        generation = generation,
                    ),
                )
        }

        val request = RouteRequest(
            origin = gpxEnd,
            destination = destination,
            profile = profile,
            approachHeadingDegrees = approachHeadingDegrees,
            generation = generation,
        )
        return when (val routed = executeTracked(generation) { routingProvider.route(request) }) {
            is RoutingResult.Success -> RoutingResult.Success(ConnectorPlan.Routed(routed.value))
            is RoutingResult.Failure -> routed
        }
    }

    /**
     * Plans a Drive Back route from a future splice anchor (with incoming heading) to the immutable
     * original starting location.
     *
     * Performs at most one bounded retry with a fresh anchor if the first attempt misses its anchor
     * deadline or hits a transient routing failure/timeout. Never snaps to a stale origin and never
     * falls back to a straight line.
     */
    suspend fun planDriveBack(
        originalStartingLocation: GeoCoordinate,
        profile: MotionProfile,
        generation: Long,
        anchorProvider: suspend (attempt: Int) -> DriveBackAnchor,
        isAnchorStillValid: (DriveBackAnchor) -> Boolean = { true },
    ): RoutingResult<ConnectorPlan> {
        val guard = beginGeneration(generation)
        if (guard is RoutingResult.Failure) return guard

        var lastError: RoutingError = RoutingError.NoRouteFound("Drive Back failed")

        for (attempt in 0..MAX_DRIVE_BACK_RETRIES) {
            checkGenerationStillCurrent(generation)?.let { return it }

            val anchor = anchorProvider(attempt)
            if (anchor.generation != generation) {
                return RoutingResult.Failure(
                    RoutingError.Cancelled(
                        reason = "Drive Back anchor generation (${anchor.generation}) does not match request generation ($generation)",
                        staleGeneration = true,
                    ),
                )
            }

            val separation = GeoDistance.metersBetween(anchor.coordinate, originalStartingLocation)
            if (separation <= zeroDistanceThresholdMeters) {
                checkGenerationStillCurrent(generation)?.let { return it }
                return RoutingResult.Success(
                    ConnectorPlan.CoalescedZeroDistance(
                        coordinate = originalStartingLocation,
                        distanceMeters = separation,
                        generation = generation,
                    ),
                )
            }

            val request = RouteRequest(
                origin = anchor.coordinate,
                destination = originalStartingLocation,
                profile = profile,
                approachHeadingDegrees = anchor.incomingHeadingDegrees,
                generation = generation,
            )

            val routed = executeTracked(generation) { routingProvider.route(request) }
            when (routed) {
                is RoutingResult.Success -> {
                    checkGenerationStillCurrent(generation)?.let { return it }
                    if (isAnchorStillValid(anchor)) {
                        return RoutingResult.Success(ConnectorPlan.Routed(routed.value))
                    }
                    lastError = RoutingError.Timeout(
                        timeoutMillis = 0L,
                        detail = "Drive Back route finished after splice anchor expired (attempt ${attempt + 1})",
                    )
                }
                is RoutingResult.Failure -> {
                    val error = routed.error
                    if (!isRetryableDriveBackError(error)) {
                        return routed
                    }
                    lastError = error
                }
            }
        }

        return RoutingResult.Failure(lastError)
    }

    private fun isRetryableDriveBackError(error: RoutingError): Boolean = when (error) {
        is RoutingError.Timeout,
        is RoutingError.Offline,
        is RoutingError.InvalidResponse,
        -> true
        is RoutingError.Cancelled,
        is RoutingError.ProviderPolicyViolation,
        is RoutingError.SnapOffsetExceeded,
        is RoutingError.NoRouteFound,
        -> false
    }

    private suspend fun <T> executeTracked(
        generation: Long,
        block: suspend () -> RoutingResult<T>,
    ): RoutingResult<T> {
        val parentJob = currentCoroutineContext()[Job]
        val childJob = Job(parentJob)
        synchronized(activeCallLock) {
            if (generation < latestGeneration.get()) {
                childJob.cancel()
                return RoutingResult.Failure(staleError(generation, latestGeneration.get()))
            }
            activeJob.set(childJob)
        }

        return try {
            val result = withContext(childJob) {
                block()
            }
            val current = latestGeneration.get()
            if (generation < current) {
                RoutingResult.Failure(staleError(generation, current))
            } else {
                result
            }
        } catch (ce: CancellationException) {
            val current = latestGeneration.get()
            if (generation < current && parentJob?.isCancelled != true) {
                RoutingResult.Failure(staleError(generation, current))
            } else {
                throw ce
            }
        } finally {
            childJob.complete()
            synchronized(activeCallLock) {
                if (activeJob.get() === childJob) {
                    activeJob.set(null)
                }
            }
        }
    }

    private fun beginGeneration(generation: Long): RoutingResult<Unit> {
        require(generation >= 0L) { "generation must be non-negative" }
        synchronized(activeCallLock) {
            val current = latestGeneration.get()
            if (generation < current) {
                return RoutingResult.Failure(staleError(generation, current))
            }
            if (generation > current) {
                latestGeneration.set(generation)
                activeJob.getAndSet(null)?.cancel(
                    CancellationException("Superseded by routing generation $generation"),
                )
            }
        }
        return RoutingResult.Success(Unit)
    }

    private fun checkGenerationStillCurrent(generation: Long): RoutingResult.Failure? {
        val current = latestGeneration.get()
        return if (generation < current) {
            RoutingResult.Failure(staleError(generation, current))
        } else {
            null
        }
    }

    private fun staleError(requestGeneration: Long, activeGeneration: Long): RoutingError.Cancelled =
        RoutingError.Cancelled(
            reason = "Stale routing request generation $requestGeneration (active generation is $activeGeneration)",
            staleGeneration = true,
        )

    companion object {
        const val DEFAULT_ZERO_DISTANCE_THRESHOLD_METERS = 1.0
        const val MAX_DRIVE_BACK_RETRIES = 1
    }
}
