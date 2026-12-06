package org.locationlab.androidemulator.routing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.ReturnTarget
import java.util.concurrent.atomic.AtomicInteger

class ConnectorRoutePlannerTest {

    private val startLoc = GeoCoordinate(37.7749, -122.4194)
    private val gpxStart = GeoCoordinate(37.7800, -122.4150)
    private val gpxEnd = GeoCoordinate(37.7850, -122.4100)

    @Test
    fun `coalesces zero-distance To Start and Return connectors without calling provider`() = runTest {
        val callCount = AtomicInteger(0)
        val countingProvider = object : RoutingProvider {
            override suspend fun route(request: RouteRequest): RoutingResult<NormalizedRoute> {
                callCount.incrementAndGet()
                return OfflineFixtureRoutingProvider(allowSyntheticGridFallback = true).route(request)
            }
        }
        val planner = ConnectorRoutePlanner(countingProvider)

        // ~0.55 m separation (<= 1.0 m threshold)
        val nearStart = GeoCoordinate(37.780005, -122.4150)
        val toStart = planner.planToStart(
            currentLocation = nearStart,
            gpxStart = gpxStart,
            profile = MotionProfile.CAR,
            generation = 1L,
        )
        assertTrue(toStart is RoutingResult.Success)
        assertTrue((toStart as RoutingResult.Success).value is ConnectorPlan.CoalescedZeroDistance)
        assertEquals(0, callCount.get())

        // Return to STARTING_LOCATION when gpxEnd == startLoc
        val returnToStarting = planner.planReturn(
            gpxEnd = startLoc,
            returnTarget = ReturnTarget.STARTING_LOCATION,
            startingLocation = startLoc,
            gpxStart = gpxStart,
            profile = MotionProfile.CAR,
            generation = 2L,
        )
        assertTrue(returnToStarting is RoutingResult.Success)
        assertTrue((returnToStarting as RoutingResult.Success).value is ConnectorPlan.CoalescedZeroDistance)
        assertEquals(0, callCount.get())

        // Return to GPX_START when gpxEnd == gpxStart
        val returnToGpxStart = planner.planReturn(
            gpxEnd = gpxStart,
            returnTarget = ReturnTarget.GPX_START,
            startingLocation = startLoc,
            gpxStart = gpxStart,
            profile = MotionProfile.CAR,
            generation = 3L,
        )
        assertTrue(returnToGpxStart is RoutingResult.Success)
        assertTrue((returnToGpxStart as RoutingResult.Success).value is ConnectorPlan.CoalescedZeroDistance)
        assertEquals(0, callCount.get())
    }

    @Test
    fun `routes non-zero To Start and Return connectors to the selected target`() = runTest {
        val recordedRequests = mutableListOf<RouteRequest>()
        val delegate = OfflineFixtureRoutingProvider(allowSyntheticGridFallback = true)
        val spyProvider = object : RoutingProvider {
            override suspend fun route(request: RouteRequest): RoutingResult<NormalizedRoute> {
                recordedRequests.add(request)
                return delegate.route(request)
            }
        }
        val planner = ConnectorRoutePlanner(spyProvider)

        val toStart = planner.planToStart(startLoc, gpxStart, MotionProfile.BIKE, generation = 1L)
        assertTrue(toStart is RoutingResult.Success && toStart.value is ConnectorPlan.Routed)

        val returnStarting = planner.planReturn(
            gpxEnd = gpxEnd,
            returnTarget = ReturnTarget.STARTING_LOCATION,
            startingLocation = startLoc,
            gpxStart = gpxStart,
            profile = MotionProfile.BIKE,
            generation = 2L,
        )
        assertTrue(returnStarting is RoutingResult.Success && returnStarting.value is ConnectorPlan.Routed)

        val returnGpxStart = planner.planReturn(
            gpxEnd = gpxEnd,
            returnTarget = ReturnTarget.GPX_START,
            startingLocation = startLoc,
            gpxStart = gpxStart,
            profile = MotionProfile.BIKE,
            generation = 3L,
        )
        assertTrue(returnGpxStart is RoutingResult.Success && returnGpxStart.value is ConnectorPlan.Routed)

        assertEquals(3, recordedRequests.size)
        assertEquals(gpxStart, recordedRequests[0].destination)
        assertEquals(startLoc, recordedRequests[1].destination)
        assertEquals(gpxStart, recordedRequests[2].destination)
    }

    @Test
    fun `cancels superseded in-flight request and rejects stale generation`() = runTest {
        val firstStarted = CompletableDeferred<Unit>()
        val allowFirstToFinish = CompletableDeferred<Unit>()
        val delegate = OfflineFixtureRoutingProvider(allowSyntheticGridFallback = true)

        val slowProvider = object : RoutingProvider {
            override suspend fun route(request: RouteRequest): RoutingResult<NormalizedRoute> {
                if (request.generation == 1L) {
                    firstStarted.complete(Unit)
                    allowFirstToFinish.await()
                }
                return delegate.route(request)
            }
        }

        val planner = ConnectorRoutePlanner(slowProvider)

        val firstDeferred = async {
            planner.planDrive(startLoc, gpxEnd, MotionProfile.CAR, generation = 1L)
        }
        firstStarted.await()

        val secondResult = planner.planDrive(startLoc, gpxStart, MotionProfile.CAR, generation = 2L)
        assertTrue(secondResult is RoutingResult.Success)
        assertEquals(2L, (secondResult as RoutingResult.Success).value.generation)

        allowFirstToFinish.complete(Unit)
        val firstResult = firstDeferred.await()
        assertTrue(firstResult is RoutingResult.Failure)
        val err = (firstResult as RoutingResult.Failure).error
        assertTrue(err is RoutingError.Cancelled && err.staleGeneration)

        // Subsequent request with older generation is rejected immediately
        val staleResult = planner.planDrive(startLoc, gpxEnd, MotionProfile.CAR, generation = 1L)
        assertTrue(staleResult is RoutingResult.Failure)
        val staleErr = (staleResult as RoutingResult.Failure).error
        assertTrue(staleErr is RoutingError.Cancelled && staleErr.staleGeneration)
    }

    @Test
    fun `Drive Back retries once with fresh anchor when first anchor expires or times out`() = runTest {
        val anchor0 = DriveBackAnchor(GeoCoordinate(37.7820, -122.4120), incomingHeadingDegrees = 180.0, generation = 5L)
        val anchor1 = DriveBackAnchor(GeoCoordinate(37.7810, -122.4130), incomingHeadingDegrees = 195.0, generation = 5L)
        val observedRequests = mutableListOf<RouteRequest>()
        val delegate = OfflineFixtureRoutingProvider(allowSyntheticGridFallback = true)

        val provider = object : RoutingProvider {
            override suspend fun route(request: RouteRequest): RoutingResult<NormalizedRoute> {
                observedRequests.add(request)
                return delegate.route(request)
            }
        }
        val planner = ConnectorRoutePlanner(provider)

        val result = planner.planDriveBack(
            originalStartingLocation = startLoc,
            profile = MotionProfile.CAR,
            generation = 5L,
            anchorProvider = { attempt -> if (attempt == 0) anchor0 else anchor1 },
            isAnchorStillValid = { anchor -> anchor == anchor1 },
        )

        assertTrue(result is RoutingResult.Success, "Expected retry to succeed: ${result.errorOrNull()}")
        val plan = (result as RoutingResult.Success).value as ConnectorPlan.Routed
        assertEquals(2, observedRequests.size)
        assertEquals(180.0, observedRequests[0].approachHeadingDegrees)
        assertEquals(195.0, observedRequests[1].approachHeadingDegrees)
        assertEquals(startLoc, observedRequests[1].destination)
        assertEquals(5L, plan.generation)
    }

    @Test
    fun `Drive Back stops after one bounded retry and never falls back to straight line`() = runTest {
        val attempts = AtomicInteger(0)
        val failingProvider = object : RoutingProvider {
            override suspend fun route(request: RouteRequest): RoutingResult<NormalizedRoute> {
                attempts.incrementAndGet()
                return RoutingResult.Failure(RoutingError.Timeout(10_000L, "Timed out"))
            }
        }
        val planner = ConnectorRoutePlanner(failingProvider)

        val result = planner.planDriveBack(
            originalStartingLocation = startLoc,
            profile = MotionProfile.CAR,
            generation = 9L,
            anchorProvider = { attempt ->
                DriveBackAnchor(
                    coordinate = GeoCoordinate(37.7820 - attempt * 0.001, -122.4120),
                    incomingHeadingDegrees = 210.0,
                    generation = 9L,
                )
            },
        )

        assertTrue(result is RoutingResult.Failure)
        assertTrue((result as RoutingResult.Failure).error is RoutingError.Timeout)
        assertEquals(2, attempts.get(), "Should attempt initial call plus exactly 1 bounded retry")
    }

    @Test
    fun `Drive Back does not retry non-retryable SnapOffsetExceeded`() = runTest {
        val attempts = AtomicInteger(0)
        val snapFailProvider = object : RoutingProvider {
            override suspend fun route(request: RouteRequest): RoutingResult<NormalizedRoute> {
                attempts.incrementAndGet()
                return RoutingResult.Failure(
                    RoutingError.SnapOffsetExceeded(EndpointKind.DESTINATION, 18.0, 5.0),
                )
            }
        }
        val planner = ConnectorRoutePlanner(snapFailProvider)

        val result = planner.planDriveBack(
            originalStartingLocation = startLoc,
            profile = MotionProfile.CAR,
            generation = 10L,
            anchorProvider = {
                DriveBackAnchor(gpxEnd, incomingHeadingDegrees = 45.0, generation = 10L)
            },
        )

        assertTrue(result is RoutingResult.Failure)
        assertTrue((result as RoutingResult.Failure).error is RoutingError.SnapOffsetExceeded)
        assertEquals(1, attempts.get())
    }

    @Test
    fun `OfflineFixtureRoutingProvider supports deterministic offline search and routes`() = runTest {
        val fixturePlace = PlaceResult(
            name = "Ferry Building",
            displayName = "Ferry Building, San Francisco, CA",
            coordinate = GeoCoordinate(37.7955, -122.3937),
            attribution = OfflineFixtureRoutingProvider.DEFAULT_ATTRIBUTION,
        )
        val fixtureProvider = OfflineFixtureRoutingProvider(
            placeFixtures = listOf(fixturePlace),
            allowSyntheticGridFallback = true,
        )

        val searchRes = fixtureProvider.search(PlaceSearchRequest(query = "ferry"))
        assertTrue(searchRes is RoutingResult.Success)
        assertEquals(1, (searchRes as RoutingResult.Success).value.size)

        val routeRes = fixtureProvider.route(RouteRequest(startLoc, gpxEnd, MotionProfile.CAR))
        assertTrue(routeRes is RoutingResult.Success)
        val route = (routeRes as RoutingResult.Success).value
        assertTrue(route.provenance.offlineFixture)
        assertTrue(route.intersectionCandidates.isNotEmpty())
        assertTrue(route.annotations.all { it.knownSpeedLimitMps == null })
    }
}
