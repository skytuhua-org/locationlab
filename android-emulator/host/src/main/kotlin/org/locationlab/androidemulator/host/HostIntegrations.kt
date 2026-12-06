package org.locationlab.androidemulator.host

import org.locationlab.androidemulator.domain.EtaEstimate
import org.locationlab.androidemulator.domain.EtaStatus
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.GpxTimingMode
import org.locationlab.androidemulator.domain.KinematicFrame
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.PhaseKind
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.Quaternion
import org.locationlab.androidemulator.domain.RawSensorFrame
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.SimulationMode
import org.locationlab.androidemulator.domain.SimulationRequest
import org.locationlab.androidemulator.domain.SimulationSource
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.StartingBaseline
import org.locationlab.androidemulator.domain.UnitConversions
import org.locationlab.androidemulator.domain.Vec3
import org.locationlab.androidemulator.gpx.BoundedGpxParser
import org.locationlab.androidemulator.protocol.PlaceResult
import org.locationlab.androidemulator.protocol.RoutePreviewResult
import org.locationlab.androidemulator.routing.ConnectorPlan
import org.locationlab.androidemulator.routing.ConnectorRoutePlanner
import org.locationlab.androidemulator.routing.DriveBackAnchor
import org.locationlab.androidemulator.routing.OfflineFixtureRoutingProvider
import org.locationlab.androidemulator.routing.PlaceSearchProvider
import org.locationlab.androidemulator.routing.PlaceSearchRequest
import org.locationlab.androidemulator.routing.RouteRequest
import org.locationlab.androidemulator.routing.RoutingProvider
import org.locationlab.androidemulator.routing.RoutingResult
import org.locationlab.androidemulator.simulation.CompiledTimeline
import org.locationlab.androidemulator.simulation.GpsObservationModel
import org.locationlab.androidemulator.simulation.SensorSynthesizer
import org.locationlab.androidemulator.simulation.TimelineCompileException
import org.locationlab.androidemulator.simulation.TimelineCompiler
import org.locationlab.androidemulator.simulation.TimelineSpliceResult
import org.locationlab.androidemulator.simulation.TimelineSplicer
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Compiled timeline abstraction consumed by [SessionCoordinator].
 * Backed by `:simulation-core`'s [CompiledTimeline] via [SimulationCoreHostTimeline].
 */
interface HostTimeline {
    val totalDurationSeconds: Double?
    val sourceLibraryId: String?
    val isHoldOnly: Boolean

    val managesPlaybackRateInternally: Boolean
        get() = false

    val initialExecutionTimeSeconds: Double
        get() = 0.0

    val effectiveRateMultiplier: Double?
        get() = null

    val rateLimited: Boolean
        get() = false

    val compiledTimeline: CompiledTimeline?
        get() = null

    fun sample(executionTimeSeconds: Double): KinematicFrame
    fun synthesizeSensors(frame: KinematicFrame, motion: MotionConfiguration): RawSensorFrame

    fun observeGps(
        frame: KinematicFrame,
        motion: MotionConfiguration,
        isHolding: Boolean,
        remainingSeconds: Double?,
    ): GpsFix {
        val bearingDeg = Math.toDegrees(frame.courseRadians).let { if (it >= 360.0 || it < 0.0) 0.0 else it }
        return GpsFix(
            coordinate = frame.position,
            speed = if (isHolding) Speed.ZERO else frame.speed,
            bearingDegrees = bearingDeg,
            satellites = 8,
        )
    }

    fun etaAt(executionTimeSeconds: Double, isPaused: Boolean, fallbackRate: PlaybackRate): EtaEstimate {
        val totalDur = totalDurationSeconds ?: return EtaEstimate(EtaStatus.NOT_APPLICABLE, null)
        val rem = ((totalDur - executionTimeSeconds).coerceAtLeast(0.0)) / fallbackRate.multiplier
        if (rem <= 1e-6) return EtaEstimate(EtaStatus.ARRIVED, null)
        return EtaEstimate(if (isPaused) EtaStatus.PAUSED else EtaStatus.TRAVELING, rem)
    }

    fun withPlaybackRate(atExecutionTimeSeconds: Double, newRate: PlaybackRate): HostTimeline = this
}

/**
 * Pluggable timeline compiler interface used by [SessionCoordinator].
 */
interface HostTimelineCompiler {
    suspend fun compile(
        request: SimulationRequest,
        baseline: StartingBaseline,
        gpxBytes: ByteArray? = null,
    ): HostTimeline

    suspend fun compileDriveBack(
        fromPosition: GeoCoordinate,
        toBaseline: StartingBaseline,
        motion: MotionConfiguration,
        maxSpeed: Speed,
        currentTimeline: HostTimeline? = null,
        currentExecutionTimeSeconds: Double = 0.0,
    ): HostTimeline
}

/**
 * Pluggable routing and place-search gateway used by [SessionCoordinator].
 */
interface HostRoutingGateway {
    suspend fun searchPlaces(query: String, near: GeoCoordinate?, limit: Int): List<PlaceResult>
    suspend fun previewRoute(origin: GeoCoordinate, destination: GeoCoordinate, profile: MotionProfile): RoutePreviewResult
}

/**
 * Real `:simulation-core` backed [HostTimeline] combining [CompiledTimeline],
 * [SensorSynthesizer] (multi-modal Car/Bike/Walking/Running/Stationary + DeviceMount),
 * and [GpsObservationModel] (bounded seeded wander decoupled from inertial sensors).
 */
class SimulationCoreHostTimeline(
    override val compiledTimeline: CompiledTimeline,
    override val sourceLibraryId: String? = null,
    override val initialExecutionTimeSeconds: Double = 0.0,
) : HostTimeline {
    private var lastAttitude: Quaternion? = null

    override val isHoldOnly: Boolean =
        compiledTimeline.mode == SimulationMode.HOLD &&
            compiledTimeline.phases.size == 1 &&
            compiledTimeline.phases[0].kind == PhaseKind.HOLD

    override val totalDurationSeconds: Double? =
        if (isHoldOnly) null else compiledTimeline.totalTravelDurationSeconds

    override val managesPlaybackRateInternally: Boolean = true

    override val effectiveRateMultiplier: Double
        get() = compiledTimeline.effectiveRateMultiplier

    override val rateLimited: Boolean
        get() = compiledTimeline.rateLimited

    override fun sample(executionTimeSeconds: Double): KinematicFrame =
        compiledTimeline.sample(executionTimeSeconds.coerceAtLeast(0.0))

    override fun synthesizeSensors(frame: KinematicFrame, motion: MotionConfiguration): RawSensorFrame {
        val result = SensorSynthesizer.synthesize(
            frame = frame,
            motion = motion,
            seed = compiledTimeline.seed,
            deliveryRateHz = SessionCoordinator.SCHEDULER_RATE_HZ,
            previousAttitude = lastAttitude,
        )
        lastAttitude = result.attitudeWorldFromBody
        return result.raw
    }

    override fun observeGps(
        frame: KinematicFrame,
        motion: MotionConfiguration,
        isHolding: Boolean,
        remainingSeconds: Double?,
    ): GpsFix {
        val obs = GpsObservationModel.observe(
            frame = frame,
            motion = motion,
            seed = compiledTimeline.seed,
            remainingToArrivalSeconds = remainingSeconds,
        )
        return if (isHolding) obs.fix.copy(speed = Speed.ZERO) else obs.fix
    }

    override fun etaAt(executionTimeSeconds: Double, isPaused: Boolean, fallbackRate: PlaybackRate): EtaEstimate =
        compiledTimeline.etaAt(executionTimeSeconds.coerceAtLeast(0.0), isPaused = isPaused)

    override fun withPlaybackRate(atExecutionTimeSeconds: Double, newRate: PlaybackRate): HostTimeline {
        val updated = compiledTimeline.withPlaybackRate(atExecutionTimeSeconds.coerceAtLeast(0.0), newRate)
        return SimulationCoreHostTimeline(
            compiledTimeline = updated,
            sourceLibraryId = sourceLibraryId,
            initialExecutionTimeSeconds = atExecutionTimeSeconds.coerceAtLeast(0.0),
        ).also { it.lastAttitude = this.lastAttitude }
    }
}

/**
 * Production [HostTimelineCompiler] wiring `:gpx-core` ([BoundedGpxParser]),
 * `:routing` ([ConnectorRoutePlanner]), and `:simulation-core` ([TimelineCompiler], [TimelineSplicer]).
 */
class SimulationCoreTimelineCompiler(
    private val routingProvider: RoutingProvider = OfflineFixtureRoutingProvider(allowSyntheticGridFallback = true),
    private val gpxParser: BoundedGpxParser = BoundedGpxParser(),
) : HostTimelineCompiler {
    private val connectorPlanner = ConnectorRoutePlanner(routingProvider)
    private val routeGeneration = AtomicLong(1L)

    override suspend fun compile(
        request: SimulationRequest,
        baseline: StartingBaseline,
        gpxBytes: ByteArray?,
    ): HostTimeline {
        val placeholderIdentity = SessionIdentity(
            sessionId = "compile-${routeGeneration.getAndIncrement()}",
            emulatorEpoch = "host",
            generation = 1L,
            timelineRevision = 1L,
        )
        val gen = routeGeneration.incrementAndGet()

        val compiled = when (val src = request.source) {
            is SimulationSource.HoldAt -> {
                TimelineCompiler.compileHold(
                    identity = placeholderIdentity,
                    target = src.target,
                    motion = request.motion,
                    seed = request.seed,
                    currentPosition = baseline.coordinate,
                )
            }
            is SimulationSource.DriveTo -> {
                val origin = src.origin ?: baseline.coordinate
                val routeVertices = when (
                    val routed = connectorPlanner.planDrive(
                        origin = origin,
                        destination = src.destination,
                        profile = request.motion.profile,
                        generation = gen,
                    )
                ) {
                    is RoutingResult.Success -> routed.value.coordinates
                    is RoutingResult.Failure -> throw TimelineCompileException(
                        "Failed to plan Drive route: ${routed.error.message}",
                    )
                }
                TimelineCompiler.compileDrive(
                    identity = placeholderIdentity,
                    routeVertices = routeVertices,
                    motion = request.motion,
                    seed = request.seed,
                    maxSpeed = request.maxSpeed,
                    requestedRate = request.playbackRate,
                    currentPosition = baseline.coordinate,
                )
            }
            is SimulationSource.GpxReplay -> {
                val bytes = gpxBytes
                    ?: throw TimelineCompileException("GPX bytes are required for GPX replay '${src.libraryId}'.")
                val doc = gpxParser.parse(bytes, sourceName = src.libraryId)
                val segment = doc.selectSegment(src.trackIndex, src.segmentIndex)
                    ?: throw TimelineCompileException(
                        "GPX segment (${src.trackIndex}, ${src.segmentIndex}) not found.",
                    )
                if (segment.points.isEmpty()) {
                    throw TimelineCompileException("Selected GPX segment has no points.")
                }

                val gpxStart = segment.points.first().coordinate
                val gpxEnd = segment.points.last().coordinate

                val toStartRoute = if (request.toStart) {
                    when (
                        val plan = connectorPlanner.planToStart(
                            currentLocation = baseline.coordinate,
                            gpxStart = gpxStart,
                            profile = request.motion.profile,
                            generation = routeGeneration.incrementAndGet(),
                        )
                    ) {
                        is RoutingResult.Success -> when (val p = plan.value) {
                            is ConnectorPlan.CoalescedZeroDistance -> null
                            is ConnectorPlan.Routed -> p.route.coordinates
                        }
                        is RoutingResult.Failure -> throw TimelineCompileException(
                            "Failed to plan To Start connector: ${plan.error.message}",
                        )
                    }
                } else {
                    null
                }

                val returnRoute = if (request.returnTarget != null) {
                    val target = request.returnTarget!!
                    when (
                        val plan = connectorPlanner.planReturn(
                            gpxEnd = gpxEnd,
                            returnTarget = target,
                            startingLocation = baseline.coordinate,
                            gpxStart = gpxStart,
                            profile = request.motion.profile,
                            generation = routeGeneration.incrementAndGet(),
                        )
                    ) {
                        is RoutingResult.Success -> when (val p = plan.value) {
                            is ConnectorPlan.CoalescedZeroDistance -> null
                            is ConnectorPlan.Routed -> p.route.coordinates
                        }
                        is RoutingResult.Failure -> throw TimelineCompileException(
                            "Failed to plan Return connector: ${plan.error.message}",
                        )
                    }
                } else {
                    null
                }

                when (request.gpxTiming ?: GpxTimingMode.RECORDED) {
                    GpxTimingMode.RECORDED -> TimelineCompiler.compileGpxRecorded(
                        identity = placeholderIdentity,
                        gpxSegment = segment,
                        motion = request.motion,
                        seed = request.seed,
                        requestedRate = request.playbackRate,
                        toStartRoute = toStartRoute,
                        returnRoute = returnRoute,
                        currentPosition = baseline.coordinate,
                        sourceLibraryId = src.libraryId,
                        maxSpeedForConnectors = request.maxSpeed,
                    )
                    GpxTimingMode.DYNAMIC -> TimelineCompiler.compileGpxDynamic(
                        identity = placeholderIdentity,
                        gpxSegment = segment,
                        motion = request.motion,
                        seed = request.seed,
                        maxSpeed = request.maxSpeed,
                        requestedRate = request.playbackRate,
                        toStartRoute = toStartRoute,
                        returnRoute = returnRoute,
                        currentPosition = baseline.coordinate,
                        sourceLibraryId = src.libraryId,
                    )
                }
            }
        }

        val sourceLibId = (request.source as? SimulationSource.GpxReplay)?.libraryId
        return SimulationCoreHostTimeline(compiledTimeline = compiled, sourceLibraryId = sourceLibId)
    }

    override suspend fun compileDriveBack(
        fromPosition: GeoCoordinate,
        toBaseline: StartingBaseline,
        motion: MotionConfiguration,
        maxSpeed: Speed,
        currentTimeline: HostTimeline?,
        currentExecutionTimeSeconds: Double,
    ): HostTimeline {
        val activeProfile = if (motion.profile.isMoving) motion.profile else MotionProfile.CAR
        val effectiveMotion = if (motion.profile.isMoving) motion else motion.copy(
            profile = activeProfile,
            mount = activeProfile.defaults.defaultMount,
        )
        val effectiveMaxSpeed = if (maxSpeed.metersPerSecond > activeProfile.defaults.maxSupportedSpeed.metersPerSecond) {
            activeProfile.defaults.maxSupportedSpeed
        } else {
            maxSpeed
        }
        val gen = routeGeneration.incrementAndGet()
        val existingCompiled = currentTimeline?.compiledTimeline

        if (existingCompiled != null) {
            val anchorTime = currentExecutionTimeSeconds.coerceAtLeast(0.0)
            val spliceAnchor = TimelineSplicer.createAnchor(existingCompiled, anchorTime)
            val incomingHeadingDeg = Math.toDegrees(spliceAnchor.courseRadians).let {
                val mod = it % 360.0
                if (mod < 0.0) mod + 360.0 else if (mod >= 360.0) 0.0 else mod
            }
            val routed = connectorPlanner.planDriveBack(
                originalStartingLocation = toBaseline.coordinate,
                profile = activeProfile,
                generation = gen,
                anchorProvider = {
                    DriveBackAnchor(
                        coordinate = spliceAnchor.position,
                        incomingHeadingDegrees = incomingHeadingDeg,
                        generation = gen,
                    )
                },
            )
            val routeVertices = when (routed) {
                is RoutingResult.Success -> when (val plan = routed.value) {
                    is ConnectorPlan.CoalescedZeroDistance -> listOf(spliceAnchor.position)
                    is ConnectorPlan.Routed -> plan.route.coordinates
                }
                is RoutingResult.Failure -> throw TimelineCompileException(
                    "Failed to plan Drive Back route: ${routed.error.message}",
                )
            }
            when (
                val spliced = TimelineSplicer.spliceDriveBack(
                    currentTimeline = existingCompiled,
                    anchor = spliceAnchor,
                    driveBackRouteVertices = routeVertices,
                    originalStartingCoordinate = toBaseline.coordinate,
                    maxSpeed = effectiveMaxSpeed,
                    currentExecutionTimeSeconds = anchorTime,
                )
            ) {
                is TimelineSpliceResult.Spliced -> return SimulationCoreHostTimeline(
                    compiledTimeline = spliced.timeline,
                    sourceLibraryId = null,
                    initialExecutionTimeSeconds = anchorTime,
                )
                is TimelineSpliceResult.Rejected -> {
                    // Fall through to standalone Drive Back compilation from current position
                }
            }
        }

        val routeVertices = when (
            val routed = connectorPlanner.planDrive(
                origin = fromPosition,
                destination = toBaseline.coordinate,
                profile = activeProfile,
                generation = routeGeneration.incrementAndGet(),
            )
        ) {
            is RoutingResult.Success -> routed.value.coordinates
            is RoutingResult.Failure -> throw TimelineCompileException(
                "Failed to plan Drive Back route: ${routed.error.message}",
            )
        }
        val compiled = TimelineCompiler.compileDrive(
            identity = SessionIdentity(
                sessionId = "driveback-$gen",
                emulatorEpoch = "host",
                generation = 1L,
                timelineRevision = 1L,
            ),
            routeVertices = routeVertices,
            motion = effectiveMotion,
            seed = 0L,
            maxSpeed = effectiveMaxSpeed,
            currentPosition = fromPosition,
        )
        return SimulationCoreHostTimeline(compiledTimeline = compiled, sourceLibraryId = null)
    }
}

/**
 * Production [HostRoutingGateway] backed by `:routing`'s [RoutingProvider] and [PlaceSearchProvider].
 */
class RoutingHostGateway(
    private val routingProvider: RoutingProvider = OfflineFixtureRoutingProvider(allowSyntheticGridFallback = true),
    private val searchProvider: PlaceSearchProvider = OfflineFixtureRoutingProvider(allowSyntheticGridFallback = true),
) : HostRoutingGateway {
    private val requestGen = AtomicLong(1L)

    override suspend fun searchPlaces(query: String, near: GeoCoordinate?, limit: Int): List<PlaceResult> {
        val result = searchProvider.search(
            PlaceSearchRequest(
                query = query,
                near = near,
                limit = limit.coerceIn(1, 20),
                explicitSubmit = true,
                generation = requestGen.incrementAndGet(),
            ),
        )
        return when (result) {
            is RoutingResult.Success -> result.value.map { place ->
                PlaceResult(
                    name = place.name,
                    coordinate = place.coordinate,
                    address = place.address ?: place.displayName,
                )
            }
            is RoutingResult.Failure -> emptyList()
        }
    }

    override suspend fun previewRoute(
        origin: GeoCoordinate,
        destination: GeoCoordinate,
        profile: MotionProfile,
    ): RoutePreviewResult {
        val effectiveProfile = if (profile.isMoving) profile else MotionProfile.CAR
        val result = routingProvider.route(
            RouteRequest(
                origin = origin,
                destination = destination,
                profile = effectiveProfile,
                generation = requestGen.incrementAndGet(),
            ),
        )
        return when (result) {
            is RoutingResult.Success -> RoutePreviewResult(
                distanceMeters = result.value.totalDistanceMeters,
                durationSeconds = result.value.totalDurationSeconds,
                geometry = result.value.coordinates,
                attribution = result.value.provenance.attribution,
            )
            is RoutingResult.Failure -> {
                val dist = haversineMeters(origin, destination)
                val speed = effectiveProfile.defaults.defaultMaxSpeed.metersPerSecond.coerceAtLeast(1.0)
                RoutePreviewResult(
                    distanceMeters = dist,
                    durationSeconds = dist / speed,
                    geometry = listOf(origin, destination),
                    attribution = "Routing unavailable (${result.error.message})",
                )
            }
        }
    }
}

internal fun haversineMeters(a: GeoCoordinate, b: GeoCoordinate): Double {
    val r = 6_371_000.0
    val dLat = Math.toRadians(b.latitudeDegrees - a.latitudeDegrees)
    val dLon = Math.toRadians(b.longitudeDegrees - a.longitudeDegrees)
    val lat1 = Math.toRadians(a.latitudeDegrees)
    val lat2 = Math.toRadians(b.latitudeDegrees)
    val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
    return 2.0 * r * atan2(sqrt(h), sqrt((1.0 - h).coerceAtLeast(0.0)))
}
