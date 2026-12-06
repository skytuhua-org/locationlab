package org.locationlab.androidemulator.simulation

import org.locationlab.androidemulator.domain.CompiledPhase
import org.locationlab.androidemulator.domain.DiscontinuityKind
import org.locationlab.androidemulator.domain.EtaEstimate
import org.locationlab.androidemulator.domain.EtaStatus
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.KinematicFrame
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.PhaseKind
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.Quaternion
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.SimulationMode
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.TerminalPolicy
import org.locationlab.androidemulator.domain.TimelineDiscontinuity
import org.locationlab.androidemulator.domain.TrafficStopEvent
import org.locationlab.androidemulator.domain.Vec3
import org.locationlab.androidemulator.gpx.GpxSegment
import org.locationlab.androidemulator.gpx.RecordedTimingResult
import org.locationlab.androidemulator.gpx.RecordedTimingValidator
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class TimelineCompileException(
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

internal sealed interface PhaseSampler {
    val phase: CompiledPhase

    fun sample(localTimeSeconds: Double): KinematicFrame
}

internal class HoldPhaseSampler(
    override val phase: CompiledPhase,
    val coordinate: GeoCoordinate,
    val courseRadians: Double = 0.0,
) : PhaseSampler {
    private val attitude = Quaternion.fromCourseClockwiseFromNorth(courseRadians)

    override fun sample(localTimeSeconds: Double): KinematicFrame {
        val t = (phase.startExecutionSeconds + localTimeSeconds.coerceAtLeast(0.0))
        return KinematicFrame(
            executionTimeSeconds = t,
            phaseIndex = phase.index,
            position = coordinate,
            velocityEnuMps = Vec3.ZERO,
            accelerationEnuMps2 = Vec3.ZERO,
            speed = Speed.ZERO,
            courseRadians = Geodesy.normalizeCourseRadians(courseRadians),
            courseRateRadPerSec = 0.0,
            curvaturePerMeter = 0.0,
            attitudeWorldFromBody = attitude,
            angularVelocityBodyRadPerSec = Vec3.ZERO,
        )
    }
}

internal class DynamicPhaseSampler(
    override val phase: CompiledPhase,
    val profile: DynamicPaceProfile,
) : PhaseSampler {
    override fun sample(localTimeSeconds: Double): KinematicFrame {
        val localT = localTimeSeconds.coerceIn(0.0, profile.totalDurationSeconds)
        val execT = phase.startExecutionSeconds + localT
        val m = profile.sampleAtTime(localT)
        val p = profile.path.sampleAtDistance(m.distanceMeters)
        val course = Geodesy.normalizeCourseRadians(p.courseRadians)
        val attitude = Quaternion.fromCourseClockwiseFromNorth(course)

        if (m.isTrafficDwell || (m.speedMps <= 1e-9 && abs(m.longitudinalAccelerationMps2) <= 1e-9)) {
            return KinematicFrame(
                executionTimeSeconds = execT,
                phaseIndex = phase.index,
                position = p.coordinate,
                velocityEnuMps = Vec3.ZERO,
                accelerationEnuMps2 = Vec3.ZERO,
                speed = Speed.ZERO,
                courseRadians = course,
                courseRateRadPerSec = 0.0,
                curvaturePerMeter = 0.0,
                attitudeWorldFromBody = attitude,
                angularVelocityBodyRadPerSec = Vec3.ZERO,
            )
        }

        val forwardW = Vec3(sin(course), cos(course), 0.0)
        val rightW = Vec3(cos(course), -sin(course), 0.0)
        val v = m.speedMps
        val psiDot = v * p.curvaturePerMeter
        val aLat = v * psiDot
        val velocityW = forwardW * v
        val accelW = forwardW * m.longitudinalAccelerationMps2 + rightW * aLat

        return KinematicFrame(
            executionTimeSeconds = execT,
            phaseIndex = phase.index,
            position = p.coordinate,
            velocityEnuMps = velocityW,
            accelerationEnuMps2 = accelW,
            speed = Speed(v),
            courseRadians = course,
            courseRateRadPerSec = psiDot,
            curvaturePerMeter = p.curvaturePerMeter,
            attitudeWorldFromBody = attitude,
            angularVelocityBodyRadPerSec = Vec3(0.0, 0.0, -psiDot),
        )
    }
}

internal class RecordedPhaseSampler(
    override val phase: CompiledPhase,
    val fit: RecordedFitResult,
    val warp: RecordedTimeWarp,
) : PhaseSampler {
    override fun sample(localTimeSeconds: Double): KinematicFrame {
        val localT = localTimeSeconds.coerceAtLeast(0.0)
        val execT = phase.startExecutionSeconds + localT
        val warped = warp.warpSample(fit, localT)
        val course = Geodesy.normalizeCourseRadians(warped.sourceSample.courseRadians)
        val attitude = Quaternion.fromCourseClockwiseFromNorth(course)
        return KinematicFrame(
            executionTimeSeconds = execT,
            phaseIndex = phase.index,
            position = warped.sourceSample.coordinate,
            velocityEnuMps = warped.velocityEnuMps,
            accelerationEnuMps2 = warped.accelerationEnuMps2,
            speed = Speed(warped.speedMps.coerceAtLeast(0.0)),
            courseRadians = course,
            courseRateRadPerSec = warped.courseRateRadPerSec,
            curvaturePerMeter = warped.sourceSample.curvaturePerMeter,
            attitudeWorldFromBody = attitude,
            angularVelocityBodyRadPerSec = Vec3(0.0, 0.0, -warped.courseRateRadPerSec),
        )
    }
}

/**
 * Immutable compiled timeline containing one or more ordered phases, explicit discontinuities,
 * modeled traffic stops, preserved source vertices, and finite ETA computation.
 */
class CompiledTimeline internal constructor(
    val identity: SessionIdentity,
    val mode: SimulationMode,
    val motion: MotionConfiguration,
    val seed: Long,
    val requestedRate: PlaybackRate,
    val effectiveRateMultiplier: Double,
    val rateLimited: Boolean,
    val terminalPolicy: TerminalPolicy,
    val phases: List<CompiledPhase>,
    val discontinuities: List<TimelineDiscontinuity>,
    val trafficStops: List<TrafficStopEvent>,
    val totalTravelDurationSeconds: Double,
    val sensorsSupported: Boolean,
    val sourceVertices: List<GeoCoordinate>,
    internal val samplers: List<PhaseSampler>,
) {
    init {
        require(phases.isNotEmpty())
        require(phases.size == samplers.size)
        require(totalTravelDurationSeconds.isFinite() && totalTravelDurationSeconds >= 0.0)
    }

    val terminalCoordinate: GeoCoordinate
        get() = sample(totalTravelDurationSeconds).position

    fun sample(executionTimeSeconds: Double): KinematicFrame {
        require(executionTimeSeconds.isFinite() && executionTimeSeconds >= 0.0)
        val sampler = findSampler(executionTimeSeconds)
        val localT = (executionTimeSeconds - sampler.phase.startExecutionSeconds).coerceAtLeast(0.0)
        return sampler.sample(localT)
    }

    fun isArrived(executionTimeSeconds: Double): Boolean {
        if (phases.size == 1 && phases[0].kind == PhaseKind.HOLD) return false
        return executionTimeSeconds >= totalTravelDurationSeconds
    }

    fun activeTrafficStopAt(executionTimeSeconds: Double): TrafficStopEvent? =
        trafficStops.firstOrNull { stop ->
            executionTimeSeconds >= stop.startExecutionSeconds &&
                executionTimeSeconds < stop.startExecutionSeconds + stop.durationSeconds
        }

    /**
     * Remaining active wall-clock dwell seconds if currently stopped at a traffic light, else null.
     * User pause time does not consume this remaining dwell.
     */
    fun remainingTrafficDwellSeconds(executionTimeSeconds: Double): Double? {
        val stop = activeTrafficStopAt(executionTimeSeconds) ?: return null
        return (stop.startExecutionSeconds + stop.durationSeconds - executionTimeSeconds).coerceAtLeast(0.0)
    }

    fun etaAt(executionTimeSeconds: Double, isPaused: Boolean = false): EtaEstimate {
        require(executionTimeSeconds.isFinite() && executionTimeSeconds >= 0.0)
        if (mode == SimulationMode.HOLD && phases.size == 1 && phases[0].kind == PhaseKind.HOLD) {
            return EtaEstimate(EtaStatus.NOT_APPLICABLE, remainingSeconds = null, includesModeledStops = false)
        }
        val remaining = (totalTravelDurationSeconds - executionTimeSeconds).coerceAtLeast(0.0)
        if (remaining <= 1e-6) {
            return EtaEstimate(EtaStatus.ARRIVED, remainingSeconds = null, includesModeledStops = trafficStops.isNotEmpty())
        }
        val status = if (isPaused) EtaStatus.PAUSED else EtaStatus.TRAVELING
        return EtaEstimate(status = status, remainingSeconds = remaining, includesModeledStops = trafficStops.isNotEmpty())
    }

    /**
     * Produces a new immutable [CompiledTimeline] with [newRate] applied at [atExecutionTimeSeconds].
     * - For Recorded GPX phases, applies a smooth C¹ cubic Hermite slew via [RecordedTimeWarp.withRateChange]
     *   with zero position jump and updated ETA.
     * - For Dynamic phases, updates effective pacing within the hard motion/speed limits (e.g. 58 km/h cap).
     */
    fun withPlaybackRate(atExecutionTimeSeconds: Double, newRate: PlaybackRate): CompiledTimeline {
        require(atExecutionTimeSeconds.isFinite() && atExecutionTimeSeconds >= 0.0)
        val nextId = identity.nextRevision()
        val activeSampler = findSampler(atExecutionTimeSeconds)

        if (activeSampler is HoldPhaseSampler) {
            return CompiledTimeline(
                identity = nextId,
                mode = mode,
                motion = motion,
                seed = seed,
                requestedRate = newRate,
                effectiveRateMultiplier = newRate.multiplier,
                rateLimited = false,
                terminalPolicy = terminalPolicy,
                phases = phases,
                discontinuities = discontinuities,
                trafficStops = trafficStops,
                totalTravelDurationSeconds = totalTravelDurationSeconds,
                sensorsSupported = sensorsSupported,
                sourceVertices = sourceVertices,
                samplers = samplers,
            )
        }

        if (activeSampler is RecordedPhaseSampler) {
            val localT = (atExecutionTimeSeconds - activeSampler.phase.startExecutionSeconds).coerceAtLeast(0.0)
            val newWarp = activeSampler.warp.withRateChange(localT, newRate)
            val remainingRecorded = newWarp.remainingExecutionSeconds(localT) ?: 0.0
            val newPhaseEnd = activeSampler.phase.startExecutionSeconds + localT + remainingRecorded
            val deltaT = newPhaseEnd - (activeSampler.phase.endExecutionSeconds ?: newPhaseEnd)

            val updatedPhases = mutableListOf<CompiledPhase>()
            val updatedSamplers = mutableListOf<PhaseSampler>()
            for (s in samplers) {
                when {
                    s.phase.index < activeSampler.phase.index -> {
                        updatedPhases.add(s.phase)
                        updatedSamplers.add(s)
                    }
                    s.phase.index == activeSampler.phase.index -> {
                        val updatedPhase = s.phase.copy(endExecutionSeconds = newPhaseEnd)
                        updatedPhases.add(updatedPhase)
                        updatedSamplers.add(RecordedPhaseSampler(updatedPhase, activeSampler.fit, newWarp))
                    }
                    else -> {
                        val shiftedPhase = s.phase.copy(
                            startExecutionSeconds = (s.phase.startExecutionSeconds + deltaT).coerceAtLeast(0.0),
                            endExecutionSeconds = s.phase.endExecutionSeconds?.let { (it + deltaT).coerceAtLeast(0.0) },
                        )
                        updatedPhases.add(shiftedPhase)
                        updatedSamplers.add(
                            when (s) {
                                is HoldPhaseSampler -> HoldPhaseSampler(shiftedPhase, s.coordinate, s.courseRadians)
                                is DynamicPhaseSampler -> DynamicPhaseSampler(shiftedPhase, s.profile)
                                is RecordedPhaseSampler -> RecordedPhaseSampler(shiftedPhase, s.fit, s.warp)
                            },
                        )
                    }
                }
            }
            val newTotal = (totalTravelDurationSeconds + deltaT).coerceAtLeast(atExecutionTimeSeconds)
            val rateValidation = RecordedTimeWarp.validateForSensorRange(activeSampler.fit, newRate)
            return CompiledTimeline(
                identity = nextId,
                mode = mode,
                motion = motion,
                seed = seed,
                requestedRate = newRate,
                effectiveRateMultiplier = newRate.multiplier,
                rateLimited = false,
                terminalPolicy = terminalPolicy,
                phases = updatedPhases,
                discontinuities = discontinuities,
                trafficStops = trafficStops,
                totalTravelDurationSeconds = newTotal,
                sensorsSupported = sensorsSupported && rateValidation is RateChangeValidation.Accepted,
                sourceVertices = sourceVertices,
                samplers = updatedSamplers,
            )
        }

        // Dynamic phase: replan with requested rate while strictly enforcing hard speed/motion caps.
        val dynSampler = activeSampler as DynamicPhaseSampler
        val localT = (atExecutionTimeSeconds - dynSampler.phase.startExecutionSeconds)
            .coerceIn(0.0, dynSampler.profile.totalDurationSeconds)
        val currentMotion = dynSampler.profile.sampleAtTime(localT)
        val remainingDist = (dynSampler.profile.path.totalLengthMeters - currentMotion.distanceMeters).coerceAtLeast(0.0)
        if (remainingDist <= 1e-3) {
            return CompiledTimeline(
                identity = nextId,
                mode = mode,
                motion = motion,
                seed = seed,
                requestedRate = newRate,
                effectiveRateMultiplier = effectiveRateMultiplier,
                rateLimited = rateLimited,
                terminalPolicy = terminalPolicy,
                phases = phases,
                discontinuities = discontinuities,
                trafficStops = trafficStops,
                totalTravelDurationSeconds = totalTravelDurationSeconds,
                sensorsSupported = sensorsSupported,
                sourceVertices = sourceVertices,
                samplers = samplers,
            )
        }
        val maxSpeed = Speed(dynSampler.profile.maxSpeedMps)
        val replanned = DynamicPacePlanner.plan(
            path = dynSampler.profile.path,
            motionProfile = dynSampler.phase.motionProfile,
            maxSpeed = maxSpeed,
            seed = seed,
            phaseIndex = dynSampler.phase.index,
            requestedRate = newRate,
        )
        // Find execution time on replanned profile corresponding to current distance for continuity
        var lo = 0.0
        var hi = replanned.totalDurationSeconds
        repeat(32) {
            val mid = 0.5 * (lo + hi)
            if (replanned.sampleAtTime(mid).distanceMeters < currentMotion.distanceMeters) lo = mid else hi = mid
        }
        val replannedAtDistT = 0.5 * (lo + hi)
        val remainingDur = (replanned.totalDurationSeconds - replannedAtDistT).coerceAtLeast(0.0)
        val newPhaseEnd = atExecutionTimeSeconds + remainingDur
        val deltaT = newPhaseEnd - (dynSampler.phase.endExecutionSeconds ?: newPhaseEnd)
        val shiftedStart = atExecutionTimeSeconds - replannedAtDistT

        val updatedPhases = mutableListOf<CompiledPhase>()
        val updatedSamplers = mutableListOf<PhaseSampler>()
        for (s in samplers) {
            when {
                s.phase.index < dynSampler.phase.index -> {
                    updatedPhases.add(s.phase)
                    updatedSamplers.add(s)
                }
                s.phase.index == dynSampler.phase.index -> {
                    val updatedPhase = s.phase.copy(
                        startExecutionSeconds = shiftedStart.coerceAtLeast(0.0),
                        endExecutionSeconds = newPhaseEnd,
                    )
                    updatedPhases.add(updatedPhase)
                    updatedSamplers.add(DynamicPhaseSampler(updatedPhase, replanned))
                }
                else -> {
                    val shiftedPhase = s.phase.copy(
                        startExecutionSeconds = (s.phase.startExecutionSeconds + deltaT).coerceAtLeast(0.0),
                        endExecutionSeconds = s.phase.endExecutionSeconds?.let { (it + deltaT).coerceAtLeast(0.0) },
                    )
                    updatedPhases.add(shiftedPhase)
                    updatedSamplers.add(
                        when (s) {
                            is HoldPhaseSampler -> HoldPhaseSampler(shiftedPhase, s.coordinate, s.courseRadians)
                            is DynamicPhaseSampler -> DynamicPhaseSampler(shiftedPhase, s.profile)
                            is RecordedPhaseSampler -> RecordedPhaseSampler(shiftedPhase, s.fit, s.warp)
                        },
                    )
                }
            }
        }
        val newTotal = (totalTravelDurationSeconds + deltaT).coerceAtLeast(atExecutionTimeSeconds)
        return CompiledTimeline(
            identity = nextId,
            mode = mode,
            motion = motion,
            seed = seed,
            requestedRate = newRate,
            effectiveRateMultiplier = replanned.effectiveRateMultiplier,
            rateLimited = replanned.rateLimited,
            terminalPolicy = terminalPolicy,
            phases = updatedPhases,
            discontinuities = discontinuities,
            trafficStops = trafficStops,
            totalTravelDurationSeconds = newTotal,
            sensorsSupported = sensorsSupported,
            sourceVertices = sourceVertices,
            samplers = updatedSamplers,
        )
    }

    private fun findSampler(t: Double): PhaseSampler {
        for (sampler in samplers) {
            val end = sampler.phase.endExecutionSeconds
            if (end == null || t < end) {
                return sampler
            }
        }
        return samplers.last()
    }
}

object TimelineCompiler {
    const val DEFAULT_MAX_ENDPOINT_SNAP_METERS = 5.0
    const val ZERO_DISTANCE_COALESCE_METERS = 1e-3
    private const val MAX_SEAMLESS_HEADING_DIFF_RAD = 0.7853981633974483 // 45 deg
    private const val MAX_SEAMLESS_SPEED_DIFF_MPS = 2.0

    fun compileHold(
        identity: SessionIdentity,
        target: GeoCoordinate,
        motion: MotionConfiguration,
        seed: Long,
        currentPosition: GeoCoordinate? = null,
    ): CompiledTimeline {
        val discontinuities = mutableListOf<TimelineDiscontinuity>()
        if (currentPosition != null && Geodesy.distanceMeters(currentPosition, target) > ZERO_DISTANCE_COALESCE_METERS) {
            discontinuities.add(TimelineDiscontinuity(0.0, 0, DiscontinuityKind.INITIAL_RELOCATION))
        }
        val phase = CompiledPhase(
            index = 0,
            kind = PhaseKind.HOLD,
            startExecutionSeconds = 0.0,
            endExecutionSeconds = null,
            motionProfile = MotionProfile.STATIONARY,
        )
        return CompiledTimeline(
            identity = identity,
            mode = SimulationMode.HOLD,
            motion = motion,
            seed = seed,
            requestedRate = PlaybackRate.ONE_X,
            effectiveRateMultiplier = 1.0,
            rateLimited = false,
            terminalPolicy = TerminalPolicy.HOLD_AT_DESTINATION,
            phases = listOf(phase),
            discontinuities = discontinuities,
            trafficStops = emptyList(),
            totalTravelDurationSeconds = 0.0,
            sensorsSupported = true,
            sourceVertices = listOf(target),
            samplers = listOf(HoldPhaseSampler(phase, target, 0.0)),
        )
    }

    fun compileDrive(
        identity: SessionIdentity,
        routeVertices: List<GeoCoordinate>,
        motion: MotionConfiguration,
        seed: Long,
        maxSpeed: Speed = motion.profile.defaults.defaultMaxSpeed,
        requestedRate: PlaybackRate = PlaybackRate.ONE_X,
        currentPosition: GeoCoordinate? = null,
        explicitTrafficCandidates: List<Double>? = null,
        trafficConfig: TrafficScheduleConfig = TrafficScheduleConfig(),
    ): CompiledTimeline {
        if (routeVertices.isEmpty()) throw TimelineCompileException("Drive route requires at least one coordinate.")
        require(motion.profile.isMoving) { "Drive requires a moving MotionProfile." }
        motion.profile.validateMaxSpeed(maxSpeed)

        val discontinuities = mutableListOf<TimelineDiscontinuity>()
        if (currentPosition != null && Geodesy.distanceMeters(currentPosition, routeVertices.first()) > ZERO_DISTANCE_COALESCE_METERS) {
            discontinuities.add(TimelineDiscontinuity(0.0, 0, DiscontinuityKind.INITIAL_RELOCATION))
        }

        val path = RoundedPath.build(routeVertices)
        val plannedStops = TrafficSchedule.planStops(
            path = path,
            motionProfile = motion.profile,
            seed = seed,
            phaseIndex = 0,
            explicitCandidateDistancesMeters = explicitTrafficCandidates,
            config = trafficConfig,
        )
        val pace = DynamicPacePlanner.plan(
            path = path,
            motionProfile = motion.profile,
            maxSpeed = maxSpeed,
            seed = seed,
            phaseIndex = 0,
            requestedRate = requestedRate,
            trafficStops = plannedStops,
        )

        val drivePhase = CompiledPhase(
            index = 0,
            kind = PhaseKind.ROUTE_DRIVE,
            startExecutionSeconds = 0.0,
            endExecutionSeconds = pace.totalDurationSeconds,
            motionProfile = motion.profile,
        )
        val terminalCourse = if (path.totalLengthMeters > 0.0) {
            path.sampleAtDistance(path.totalLengthMeters).courseRadians
        } else {
            0.0
        }
        val terminalPhase = CompiledPhase(
            index = 1,
            kind = PhaseKind.TERMINAL_HOLD,
            startExecutionSeconds = pace.totalDurationSeconds,
            endExecutionSeconds = null,
            motionProfile = MotionProfile.STATIONARY,
        )

        return CompiledTimeline(
            identity = identity,
            mode = SimulationMode.DRIVE,
            motion = motion,
            seed = seed,
            requestedRate = requestedRate,
            effectiveRateMultiplier = pace.effectiveRateMultiplier,
            rateLimited = pace.rateLimited,
            terminalPolicy = TerminalPolicy.HOLD_AT_DESTINATION,
            phases = listOf(drivePhase, terminalPhase),
            discontinuities = discontinuities,
            trafficStops = pace.trafficStopEvents,
            totalTravelDurationSeconds = pace.totalDurationSeconds,
            sensorsSupported = true,
            sourceVertices = routeVertices.toList(),
            samplers = listOf(
                DynamicPhaseSampler(drivePhase, pace),
                HoldPhaseSampler(terminalPhase, routeVertices.last(), terminalCourse),
            ),
        )
    }

    fun compileGpxRecorded(
        identity: SessionIdentity,
        gpxSegment: GpxSegment,
        motion: MotionConfiguration,
        seed: Long,
        requestedRate: PlaybackRate = PlaybackRate.ONE_X,
        toStartRoute: List<GeoCoordinate>? = null,
        returnRoute: List<GeoCoordinate>? = null,
        currentPosition: GeoCoordinate? = null,
        sourceLibraryId: String? = null,
        maxEndpointSnapMeters: Double = DEFAULT_MAX_ENDPOINT_SNAP_METERS,
        maxSpeedForConnectors: Speed = motion.profile.defaults.defaultMaxSpeed,
    ): CompiledTimeline {
        val validated = when (val result = RecordedTimingValidator.validate(gpxSegment)) {
            is RecordedTimingResult.Valid -> result
            is RecordedTimingResult.Invalid -> throw TimelineCompileException(
                "Recorded GPX timing validation failed (${result.reason}): ${result.message}",
            )
        }

        val fit = RecordedPathFitter.fit(validated)
        val rateValidation = RecordedTimeWarp.validateForSensorRange(fit, requestedRate)
        val sensorsSupported = fit.sensorsSupported && rateValidation is RateChangeValidation.Accepted

        val phases = mutableListOf<CompiledPhase>()
        val samplers = mutableListOf<PhaseSampler>()
        val discontinuities = mutableListOf<TimelineDiscontinuity>()
        val trafficStops = mutableListOf<TrafficStopEvent>()
        val allSourceVertices = mutableListOf<GeoCoordinate>()
        var cursorT = 0.0

        val gpxStartSample = fit.sampleAtSourceTime(0.0)
        val gpxStartCoord = gpxStartSample.coordinate
        val gpxStartSpeedAtRate = gpxStartSample.speedMps * requestedRate.multiplier

        // 1. Optional To Start connector (coalesce zero-distance cleanly).
        if (toStartRoute != null && toStartRoute.size >= 2) {
            val connectorPath = RoundedPath.build(toStartRoute)
            if (connectorPath.totalLengthMeters > ZERO_DISTANCE_COALESCE_METERS) {
                val endGap = Geodesy.distanceMeters(toStartRoute.last(), gpxStartCoord)
                if (endGap > maxEndpointSnapMeters) {
                    throw TimelineCompileException(
                        "To Start connector ends ${"%.2f".format(endGap)} m from GPX start (limit $maxEndpointSnapMeters m).",
                    )
                }
                val approachCourse = connectorPath.sampleAtDistance(connectorPath.totalLengthMeters).courseRadians
                if (gpxStartSpeedAtRate > MAX_SEAMLESS_SPEED_DIFF_MPS) {
                    val headingDiff = abs(Geodesy.shortestAngleDeltaRadians(approachCourse, gpxStartSample.courseRadians))
                    if (headingDiff > MAX_SEAMLESS_HEADING_DIFF_RAD) {
                        throw TimelineCompileException(
                            "To Start connector heading (${"%.1f".format(Math.toDegrees(headingDiff))} deg mismatch) is incompatible with moving Recorded GPX start.",
                        )
                    }
                }
                val entrySpeed = gpxStartSpeedAtRate.coerceAtMost(maxSpeedForConnectors.metersPerSecond)
                val connectorPace = DynamicPacePlanner.plan(
                    path = connectorPath,
                    motionProfile = motion.profile,
                    maxSpeed = maxSpeedForConnectors,
                    seed = seed,
                    phaseIndex = phases.size,
                    requestedRate = requestedRate,
                    terminalSpeedMps = entrySpeed,
                )
                val phase = CompiledPhase(
                    index = phases.size,
                    kind = PhaseKind.TO_START_CONNECTOR,
                    startExecutionSeconds = cursorT,
                    endExecutionSeconds = cursorT + connectorPace.totalDurationSeconds,
                    motionProfile = motion.profile,
                )
                phases.add(phase)
                samplers.add(DynamicPhaseSampler(phase, connectorPace))
                allSourceVertices.addAll(toStartRoute)
                cursorT += connectorPace.totalDurationSeconds
            }
        } else if (currentPosition != null && Geodesy.distanceMeters(currentPosition, gpxStartCoord) > ZERO_DISTANCE_COALESCE_METERS) {
            discontinuities.add(TimelineDiscontinuity(0.0, 0, DiscontinuityKind.INITIAL_RELOCATION))
        }

        // 2. Recorded GPX phase.
        val warp = RecordedTimeWarp.constant(fit.durationSeconds, requestedRate)
        val recordedExecDuration = warp.remainingExecutionSeconds(0.0) ?: 0.0
        val gpxPhase = CompiledPhase(
            index = phases.size,
            kind = PhaseKind.GPX_RECORDED,
            startExecutionSeconds = cursorT,
            endExecutionSeconds = cursorT + recordedExecDuration,
            motionProfile = motion.profile,
            sourceLibraryId = sourceLibraryId,
        )
        phases.add(gpxPhase)
        samplers.add(RecordedPhaseSampler(gpxPhase, fit, warp))
        allSourceVertices.addAll(validated.knots.map { it.coordinate })
        cursorT += recordedExecDuration

        val gpxEndSample = fit.sampleAtSourceTime(fit.durationSeconds)
        var terminalCoord = gpxEndSample.coordinate
        var terminalCourse = gpxEndSample.courseRadians

        // 3. Optional Return connector (coalesce zero-distance cleanly).
        if (returnRoute != null && returnRoute.size >= 2) {
            val returnPath = RoundedPath.build(returnRoute)
            if (returnPath.totalLengthMeters > ZERO_DISTANCE_COALESCE_METERS) {
                val startGap = Geodesy.distanceMeters(gpxEndSample.coordinate, returnRoute.first())
                if (startGap > maxEndpointSnapMeters) {
                    throw TimelineCompileException(
                        "Return connector starts ${"%.2f".format(startGap)} m from GPX end (limit $maxEndpointSnapMeters m).",
                    )
                }
                val gpxEndSpeedAtRate = gpxEndSample.speedMps * requestedRate.multiplier
                val returnInitialCourse = returnPath.sampleAtDistance(0.0).courseRadians
                if (gpxEndSpeedAtRate > MAX_SEAMLESS_SPEED_DIFF_MPS) {
                    val headingDiff = abs(Geodesy.shortestAngleDeltaRadians(gpxEndSample.courseRadians, returnInitialCourse))
                    if (headingDiff > MAX_SEAMLESS_HEADING_DIFF_RAD) {
                        throw TimelineCompileException(
                            "Return connector heading (${"%.1f".format(Math.toDegrees(headingDiff))} deg mismatch) is incompatible with moving Recorded GPX end.",
                        )
                    }
                }
                val returnPace = DynamicPacePlanner.plan(
                    path = returnPath,
                    motionProfile = motion.profile,
                    maxSpeed = maxSpeedForConnectors,
                    seed = seed,
                    phaseIndex = phases.size,
                    requestedRate = requestedRate,
                    initialSpeedMps = gpxEndSpeedAtRate.coerceAtMost(maxSpeedForConnectors.metersPerSecond),
                    terminalSpeedMps = 0.0,
                )
                val phase = CompiledPhase(
                    index = phases.size,
                    kind = PhaseKind.RETURN_CONNECTOR,
                    startExecutionSeconds = cursorT,
                    endExecutionSeconds = cursorT + returnPace.totalDurationSeconds,
                    motionProfile = motion.profile,
                )
                phases.add(phase)
                samplers.add(DynamicPhaseSampler(phase, returnPace))
                allSourceVertices.addAll(returnRoute)
                cursorT += returnPace.totalDurationSeconds
                terminalCoord = returnRoute.last()
                terminalCourse = returnPath.sampleAtDistance(returnPath.totalLengthMeters).courseRadians
            }
        }

        // 4. Terminal Hold phase.
        val terminalPhase = CompiledPhase(
            index = phases.size,
            kind = PhaseKind.TERMINAL_HOLD,
            startExecutionSeconds = cursorT,
            endExecutionSeconds = null,
            motionProfile = MotionProfile.STATIONARY,
        )
        phases.add(terminalPhase)
        samplers.add(HoldPhaseSampler(terminalPhase, terminalCoord, terminalCourse))

        return CompiledTimeline(
            identity = identity,
            mode = SimulationMode.GPX,
            motion = motion,
            seed = seed,
            requestedRate = requestedRate,
            effectiveRateMultiplier = requestedRate.multiplier,
            rateLimited = false,
            terminalPolicy = TerminalPolicy.HOLD_AT_DESTINATION,
            phases = phases.toList(),
            discontinuities = discontinuities.toList(),
            trafficStops = trafficStops.toList(),
            totalTravelDurationSeconds = cursorT,
            sensorsSupported = sensorsSupported,
            sourceVertices = allSourceVertices.toList(),
            samplers = samplers.toList(),
        )
    }

    fun compileGpxDynamic(
        identity: SessionIdentity,
        gpxSegment: GpxSegment,
        motion: MotionConfiguration,
        seed: Long,
        maxSpeed: Speed = motion.profile.defaults.defaultMaxSpeed,
        requestedRate: PlaybackRate = PlaybackRate.ONE_X,
        toStartRoute: List<GeoCoordinate>? = null,
        returnRoute: List<GeoCoordinate>? = null,
        currentPosition: GeoCoordinate? = null,
        sourceLibraryId: String? = null,
        explicitTrafficCandidates: List<Double>? = null,
        trafficConfig: TrafficScheduleConfig = TrafficScheduleConfig(),
        maxEndpointSnapMeters: Double = DEFAULT_MAX_ENDPOINT_SNAP_METERS,
    ): CompiledTimeline {
        if (gpxSegment.points.isEmpty()) throw TimelineCompileException("GPX segment contains no points.")
        require(motion.profile.isMoving) { "Dynamic GPX requires a moving MotionProfile." }
        motion.profile.validateMaxSpeed(maxSpeed)

        val gpxCoords = gpxSegment.points.map { it.coordinate }
        val phases = mutableListOf<CompiledPhase>()
        val samplers = mutableListOf<PhaseSampler>()
        val discontinuities = mutableListOf<TimelineDiscontinuity>()
        val allStops = mutableListOf<TrafficStopEvent>()
        val allSourceVertices = mutableListOf<GeoCoordinate>()
        var cursorT = 0.0
        var rateLimited = false
        var effectiveRate = requestedRate.multiplier
        var lastStopCoord: GeoCoordinate? = null

        // 1. Optional To Start connector (coalesce zero-distance).
        if (toStartRoute != null && toStartRoute.size >= 2) {
            val connectorPath = RoundedPath.build(toStartRoute)
            if (connectorPath.totalLengthMeters > ZERO_DISTANCE_COALESCE_METERS) {
                val endGap = Geodesy.distanceMeters(toStartRoute.last(), gpxCoords.first())
                if (endGap > maxEndpointSnapMeters) {
                    throw TimelineCompileException(
                        "To Start connector ends ${"%.2f".format(endGap)} m from GPX start (limit $maxEndpointSnapMeters m).",
                    )
                }
                val connectorStops = TrafficSchedule.planStops(
                    path = connectorPath,
                    motionProfile = motion.profile,
                    seed = seed,
                    phaseIndex = phases.size,
                    config = trafficConfig,
                )
                val pace = DynamicPacePlanner.plan(
                    path = connectorPath,
                    motionProfile = motion.profile,
                    maxSpeed = maxSpeed,
                    seed = seed,
                    phaseIndex = phases.size,
                    requestedRate = requestedRate,
                    trafficStops = connectorStops,
                    terminalSpeedMps = 0.0,
                )
                val phase = CompiledPhase(
                    index = phases.size,
                    kind = PhaseKind.TO_START_CONNECTOR,
                    startExecutionSeconds = cursorT,
                    endExecutionSeconds = cursorT + pace.totalDurationSeconds,
                    motionProfile = motion.profile,
                )
                phases.add(phase)
                samplers.add(DynamicPhaseSampler(phase, pace))
                allStops.addAll(
                    pace.trafficStopEvents.map { it.copy(startExecutionSeconds = it.startExecutionSeconds + cursorT) },
                )
                if (connectorStops.isNotEmpty()) {
                    lastStopCoord = connectorPath.sampleAtDistance(connectorStops.last().distanceAlongPathMeters).coordinate
                }
                allSourceVertices.addAll(toStartRoute)
                cursorT += pace.totalDurationSeconds
                rateLimited = rateLimited || pace.rateLimited
            }
        } else if (currentPosition != null && Geodesy.distanceMeters(currentPosition, gpxCoords.first()) > ZERO_DISTANCE_COALESCE_METERS) {
            discontinuities.add(TimelineDiscontinuity(0.0, 0, DiscontinuityKind.INITIAL_RELOCATION))
        }

        // 2. Dynamic GPX phase (timestamps intentionally ignored per user Dynamic selection).
        val gpxPath = RoundedPath.build(gpxCoords)
        val rawGpxStops = TrafficSchedule.planStops(
            path = gpxPath,
            motionProfile = motion.profile,
            seed = seed,
            phaseIndex = phases.size,
            explicitCandidateDistancesMeters = explicitTrafficCandidates,
            config = trafficConfig,
        )
        // Filter out any stop too close to a stop from the previous phase to avoid duplicated lights at phase boundaries.
        val gpxStops = rawGpxStops.filter { stop ->
            val prev = lastStopCoord ?: return@filter true
            val coord = gpxPath.sampleAtDistance(stop.distanceAlongPathMeters).coordinate
            Geodesy.distanceMeters(prev, coord) >= trafficConfig.minSpacingMeters
        }
        val gpxPace = DynamicPacePlanner.plan(
            path = gpxPath,
            motionProfile = motion.profile,
            maxSpeed = maxSpeed,
            seed = seed,
            phaseIndex = phases.size,
            requestedRate = requestedRate,
            trafficStops = gpxStops,
            initialSpeedMps = 0.0,
            terminalSpeedMps = 0.0,
        )
        val gpxPhase = CompiledPhase(
            index = phases.size,
            kind = PhaseKind.GPX_DYNAMIC,
            startExecutionSeconds = cursorT,
            endExecutionSeconds = cursorT + gpxPace.totalDurationSeconds,
            motionProfile = motion.profile,
            sourceLibraryId = sourceLibraryId,
        )
        phases.add(gpxPhase)
        samplers.add(DynamicPhaseSampler(gpxPhase, gpxPace))
        allStops.addAll(
            gpxPace.trafficStopEvents.map { it.copy(startExecutionSeconds = it.startExecutionSeconds + cursorT) },
        )
        if (gpxStops.isNotEmpty()) {
            lastStopCoord = gpxPath.sampleAtDistance(gpxStops.last().distanceAlongPathMeters).coordinate
        }
        allSourceVertices.addAll(gpxCoords)
        cursorT += gpxPace.totalDurationSeconds
        rateLimited = rateLimited || gpxPace.rateLimited
        effectiveRate = gpxPace.effectiveRateMultiplier

        var terminalCoord = gpxCoords.last()
        var terminalCourse = if (gpxPath.totalLengthMeters > 0.0) {
            gpxPath.sampleAtDistance(gpxPath.totalLengthMeters).courseRadians
        } else {
            0.0
        }

        // 3. Optional Return connector (coalesce zero-distance).
        if (returnRoute != null && returnRoute.size >= 2) {
            val returnPath = RoundedPath.build(returnRoute)
            if (returnPath.totalLengthMeters > ZERO_DISTANCE_COALESCE_METERS) {
                val startGap = Geodesy.distanceMeters(gpxCoords.last(), returnRoute.first())
                if (startGap > maxEndpointSnapMeters) {
                    throw TimelineCompileException(
                        "Return connector starts ${"%.2f".format(startGap)} m from GPX end (limit $maxEndpointSnapMeters m).",
                    )
                }
                val rawReturnStops = TrafficSchedule.planStops(
                    path = returnPath,
                    motionProfile = motion.profile,
                    seed = seed,
                    phaseIndex = phases.size,
                    config = trafficConfig,
                )
                val returnStops = rawReturnStops.filter { stop ->
                    val prev = lastStopCoord ?: return@filter true
                    val coord = returnPath.sampleAtDistance(stop.distanceAlongPathMeters).coordinate
                    Geodesy.distanceMeters(prev, coord) >= trafficConfig.minSpacingMeters
                }
                val returnPace = DynamicPacePlanner.plan(
                    path = returnPath,
                    motionProfile = motion.profile,
                    maxSpeed = maxSpeed,
                    seed = seed,
                    phaseIndex = phases.size,
                    requestedRate = requestedRate,
                    trafficStops = returnStops,
                    initialSpeedMps = 0.0,
                    terminalSpeedMps = 0.0,
                )
                val returnPhase = CompiledPhase(
                    index = phases.size,
                    kind = PhaseKind.RETURN_CONNECTOR,
                    startExecutionSeconds = cursorT,
                    endExecutionSeconds = cursorT + returnPace.totalDurationSeconds,
                    motionProfile = motion.profile,
                )
                phases.add(returnPhase)
                samplers.add(DynamicPhaseSampler(returnPhase, returnPace))
                allStops.addAll(
                    returnPace.trafficStopEvents.map { it.copy(startExecutionSeconds = it.startExecutionSeconds + cursorT) },
                )
                allSourceVertices.addAll(returnRoute)
                cursorT += returnPace.totalDurationSeconds
                rateLimited = rateLimited || returnPace.rateLimited
                terminalCoord = returnRoute.last()
                terminalCourse = returnPath.sampleAtDistance(returnPath.totalLengthMeters).courseRadians
            }
        }

        // 4. Terminal Hold phase.
        val terminalPhase = CompiledPhase(
            index = phases.size,
            kind = PhaseKind.TERMINAL_HOLD,
            startExecutionSeconds = cursorT,
            endExecutionSeconds = null,
            motionProfile = MotionProfile.STATIONARY,
        )
        phases.add(terminalPhase)
        samplers.add(HoldPhaseSampler(terminalPhase, terminalCoord, terminalCourse))

        return CompiledTimeline(
            identity = identity,
            mode = SimulationMode.GPX,
            motion = motion,
            seed = seed,
            requestedRate = requestedRate,
            effectiveRateMultiplier = effectiveRate,
            rateLimited = rateLimited,
            terminalPolicy = TerminalPolicy.HOLD_AT_DESTINATION,
            phases = phases.toList(),
            discontinuities = discontinuities.toList(),
            trafficStops = allStops.toList(),
            totalTravelDurationSeconds = cursorT,
            sensorsSupported = true,
            sourceVertices = allSourceVertices.toList(),
            samplers = samplers.toList(),
        )
    }
}
