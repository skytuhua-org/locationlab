package org.locationlab.androidemulator.simulation

import org.locationlab.androidemulator.domain.CompiledPhase
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.PhaseKind
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.Quaternion
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.TerminalPolicy
import org.locationlab.androidemulator.domain.TrafficStopEvent

data class SpliceAnchor(
    val identity: SessionIdentity,
    val executionTimeSeconds: Double,
    val position: GeoCoordinate,
    val speedMps: Double,
    val courseRadians: Double,
    val attitudeWorldFromBody: Quaternion,
    val curvaturePerMeter: Double,
) {
    init {
        require(executionTimeSeconds.isFinite() && executionTimeSeconds >= 0.0)
        require(speedMps.isFinite() && speedMps >= 0.0)
        require(courseRadians.isFinite())
        require(curvaturePerMeter.isFinite())
        require(attitudeWorldFromBody.isNormalized(1e-6))
    }
}

enum class SpliceRejectionReason {
    STALE_IDENTITY,
    ANCHOR_TIME_MISMATCH,
    ANCHOR_POSITION_MISMATCH,
    ROUTE_ORIGIN_SNAP_EXCEEDED,
    ROUTE_DESTINATION_SNAP_EXCEEDED,
    EMPTY_ROUTE,
}

sealed interface TimelineSpliceResult {
    data class Spliced(val timeline: CompiledTimeline) : TimelineSpliceResult
    data class Rejected(val reason: SpliceRejectionReason, val message: String) : TimelineSpliceResult
}

/**
 * Splices a Drive Back suffix onto an active timeline at a validated future [SpliceAnchor],
 * preserving sessionId, emulatorEpoch, generation, execution clock, and seed while bumping
 * timelineRevision and setting terminalPolicy = TerminalPolicy.RESTORE_ON_ARRIVAL.
 */
object TimelineSplicer {
    fun createAnchor(timeline: CompiledTimeline, atExecutionTimeSeconds: Double): SpliceAnchor {
        require(atExecutionTimeSeconds.isFinite() && atExecutionTimeSeconds >= 0.0)
        val frame = timeline.sample(atExecutionTimeSeconds)
        return SpliceAnchor(
            identity = timeline.identity,
            executionTimeSeconds = atExecutionTimeSeconds,
            position = frame.position,
            speedMps = frame.speed.metersPerSecond,
            courseRadians = frame.courseRadians,
            attitudeWorldFromBody = frame.attitudeWorldFromBody,
            curvaturePerMeter = frame.curvaturePerMeter,
        )
    }

    fun spliceDriveBack(
        currentTimeline: CompiledTimeline,
        anchor: SpliceAnchor,
        driveBackRouteVertices: List<GeoCoordinate>,
        originalStartingCoordinate: GeoCoordinate,
        maxSpeed: Speed = if (currentTimeline.motion.profile.isMoving) {
            currentTimeline.motion.profile.defaults.defaultMaxSpeed
        } else {
            MotionProfile.CAR.defaults.defaultMaxSpeed
        },
        requestedRate: PlaybackRate = currentTimeline.requestedRate,
        currentExecutionTimeSeconds: Double = anchor.executionTimeSeconds,
        maxEndpointSnapMeters: Double = TimelineCompiler.DEFAULT_MAX_ENDPOINT_SNAP_METERS,
        anchorPositionToleranceMeters: Double = 5.0,
        trafficConfig: TrafficScheduleConfig = TrafficScheduleConfig(),
    ): TimelineSpliceResult {
        // 1. Validate generation & revision fencing (reject stale anchor).
        if (anchor.identity.isStaleComparedTo(currentTimeline.identity) ||
            anchor.identity != currentTimeline.identity
        ) {
            return TimelineSpliceResult.Rejected(
                reason = SpliceRejectionReason.STALE_IDENTITY,
                message = "Splice anchor identity ${anchor.identity} does not match active timeline ${currentTimeline.identity}.",
            )
        }

        // 2. Anchor must not lie in the past relative to current execution time.
        if (anchor.executionTimeSeconds + 1e-6 < currentExecutionTimeSeconds) {
            return TimelineSpliceResult.Rejected(
                reason = SpliceRejectionReason.ANCHOR_TIME_MISMATCH,
                message = "Splice anchor time ${anchor.executionTimeSeconds}s is behind current execution time ${currentExecutionTimeSeconds}s.",
            )
        }

        // 3. Verify anchor position matches the active timeline at anchor.executionTimeSeconds.
        val expectedFrame = currentTimeline.sample(anchor.executionTimeSeconds)
        val posError = Geodesy.distanceMeters(expectedFrame.position, anchor.position)
        if (posError > anchorPositionToleranceMeters) {
            return TimelineSpliceResult.Rejected(
                reason = SpliceRejectionReason.ANCHOR_POSITION_MISMATCH,
                message = "Anchor position differs from timeline by ${"%.2f".format(posError)} m (tolerance $anchorPositionToleranceMeters m).",
            )
        }

        val activeProfile = if (currentTimeline.motion.profile.isMoving) {
            currentTimeline.motion.profile
        } else {
            MotionProfile.CAR
        }
        val nextIdentity = currentTimeline.identity.nextRevision()

        // Preserve prefix phases up to anchor.executionTimeSeconds.
        val prefixPhases = mutableListOf<CompiledPhase>()
        val prefixSamplers = mutableListOf<PhaseSampler>()
        val prefixStops = mutableListOf<TrafficStopEvent>()

        for (sampler in currentTimeline.samplers) {
            val phase = sampler.phase
            if (phase.startExecutionSeconds >= anchor.executionTimeSeconds && prefixPhases.isNotEmpty()) {
                break
            }
            val clippedEnd = minOf(phase.endExecutionSeconds ?: Double.POSITIVE_INFINITY, anchor.executionTimeSeconds)
            val clippedPhase = phase.copy(
                index = prefixPhases.size,
                endExecutionSeconds = clippedEnd,
            )
            prefixPhases.add(clippedPhase)
            prefixSamplers.add(
                when (sampler) {
                    is HoldPhaseSampler -> HoldPhaseSampler(clippedPhase, sampler.coordinate, sampler.courseRadians)
                    is DynamicPhaseSampler -> DynamicPhaseSampler(clippedPhase, sampler.profile)
                    is RecordedPhaseSampler -> RecordedPhaseSampler(clippedPhase, sampler.fit, sampler.warp)
                },
            )
        }
        prefixStops.addAll(currentTimeline.trafficStops.filter { it.startExecutionSeconds < anchor.executionTimeSeconds })

        // 4. Coalesce zero-distance Drive Back (already at original starting location).
        val directDistToStart = Geodesy.distanceMeters(anchor.position, originalStartingCoordinate)
        if (directDistToStart <= TimelineCompiler.ZERO_DISTANCE_COALESCE_METERS) {
            val terminalPhase = CompiledPhase(
                index = prefixPhases.size,
                kind = PhaseKind.TERMINAL_HOLD,
                startExecutionSeconds = anchor.executionTimeSeconds,
                endExecutionSeconds = null,
                motionProfile = MotionProfile.STATIONARY,
            )
            prefixPhases.add(terminalPhase)
            prefixSamplers.add(HoldPhaseSampler(terminalPhase, originalStartingCoordinate, anchor.courseRadians))
            return TimelineSpliceResult.Spliced(
                CompiledTimeline(
                    identity = nextIdentity,
                    mode = currentTimeline.mode,
                    motion = currentTimeline.motion,
                    seed = currentTimeline.seed,
                    requestedRate = requestedRate,
                    effectiveRateMultiplier = 1.0,
                    rateLimited = false,
                    terminalPolicy = TerminalPolicy.RESTORE_ON_ARRIVAL,
                    phases = prefixPhases,
                    discontinuities = currentTimeline.discontinuities.filter { it.executionTimeSeconds <= anchor.executionTimeSeconds },
                    trafficStops = prefixStops,
                    totalTravelDurationSeconds = anchor.executionTimeSeconds,
                    sensorsSupported = currentTimeline.sensorsSupported,
                    sourceVertices = currentTimeline.sourceVertices,
                    samplers = prefixSamplers,
                ),
            )
        }

        if (driveBackRouteVertices.size < 2) {
            return TimelineSpliceResult.Rejected(
                reason = SpliceRejectionReason.EMPTY_ROUTE,
                message = "Drive Back requires a valid road route with at least two vertices.",
            )
        }

        val originSnap = Geodesy.distanceMeters(anchor.position, driveBackRouteVertices.first())
        if (originSnap > maxEndpointSnapMeters) {
            return TimelineSpliceResult.Rejected(
                reason = SpliceRejectionReason.ROUTE_ORIGIN_SNAP_EXCEEDED,
                message = "Drive Back route origin is ${"%.2f".format(originSnap)} m from splice anchor (limit $maxEndpointSnapMeters m).",
            )
        }

        val destSnap = Geodesy.distanceMeters(driveBackRouteVertices.last(), originalStartingCoordinate)
        if (destSnap > maxEndpointSnapMeters) {
            return TimelineSpliceResult.Rejected(
                reason = SpliceRejectionReason.ROUTE_DESTINATION_SNAP_EXCEEDED,
                message = "Drive Back route destination is ${"%.2f".format(destSnap)} m from original starting location (limit $maxEndpointSnapMeters m).",
            )
        }

        val returnPath = RoundedPath.build(driveBackRouteVertices)
        val driveBackPhaseIndex = prefixPhases.size
        val plannedStops = TrafficSchedule.planStops(
            path = returnPath,
            motionProfile = activeProfile,
            seed = currentTimeline.seed,
            phaseIndex = driveBackPhaseIndex,
            config = trafficConfig,
        )
        val pace = DynamicPacePlanner.plan(
            path = returnPath,
            motionProfile = activeProfile,
            maxSpeed = maxSpeed,
            seed = currentTimeline.seed,
            phaseIndex = driveBackPhaseIndex,
            requestedRate = requestedRate,
            trafficStops = plannedStops,
            initialSpeedMps = anchor.speedMps.coerceAtMost(maxSpeed.metersPerSecond),
            terminalSpeedMps = 0.0,
        )

        val driveBackPhase = CompiledPhase(
            index = driveBackPhaseIndex,
            kind = PhaseKind.DRIVE_BACK,
            startExecutionSeconds = anchor.executionTimeSeconds,
            endExecutionSeconds = anchor.executionTimeSeconds + pace.totalDurationSeconds,
            motionProfile = activeProfile,
        )
        val totalTravelEnd = anchor.executionTimeSeconds + pace.totalDurationSeconds
        val terminalCourse = if (returnPath.totalLengthMeters > 0.0) {
            returnPath.sampleAtDistance(returnPath.totalLengthMeters).courseRadians
        } else {
            anchor.courseRadians
        }
        val terminalPhase = CompiledPhase(
            index = driveBackPhaseIndex + 1,
            kind = PhaseKind.TERMINAL_HOLD,
            startExecutionSeconds = totalTravelEnd,
            endExecutionSeconds = null,
            motionProfile = MotionProfile.STATIONARY,
        )

        prefixPhases.add(driveBackPhase)
        prefixPhases.add(terminalPhase)
        prefixSamplers.add(DynamicPhaseSampler(driveBackPhase, pace))
        prefixSamplers.add(HoldPhaseSampler(terminalPhase, originalStartingCoordinate, terminalCourse))
        prefixStops.addAll(
            pace.trafficStopEvents.map { it.copy(startExecutionSeconds = it.startExecutionSeconds + anchor.executionTimeSeconds) },
        )

        return TimelineSpliceResult.Spliced(
            CompiledTimeline(
                identity = nextIdentity,
                mode = currentTimeline.mode,
                motion = currentTimeline.motion,
                seed = currentTimeline.seed,
                requestedRate = requestedRate,
                effectiveRateMultiplier = pace.effectiveRateMultiplier,
                rateLimited = pace.rateLimited,
                terminalPolicy = TerminalPolicy.RESTORE_ON_ARRIVAL,
                phases = prefixPhases,
                discontinuities = currentTimeline.discontinuities.filter { it.executionTimeSeconds <= anchor.executionTimeSeconds },
                trafficStops = prefixStops,
                totalTravelDurationSeconds = totalTravelEnd,
                sensorsSupported = true,
                sourceVertices = currentTimeline.sourceVertices + driveBackRouteVertices,
                samplers = prefixSamplers,
            ),
        )
    }
}
