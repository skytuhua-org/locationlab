package org.locationlab.androidemulator.host

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.locationlab.androidemulator.bridge.BaselineCapture
import org.locationlab.androidemulator.bridge.ChannelReadbackTracker
import org.locationlab.androidemulator.bridge.EmulatorIdentity
import org.locationlab.androidemulator.bridge.EmulatorTransport
import org.locationlab.androidemulator.bridge.PhysicalModelRestoreStrategy
import org.locationlab.androidemulator.bridge.SensorRestoreStrategy
import org.locationlab.androidemulator.domain.EmulatorCapabilities
import org.locationlab.androidemulator.domain.EtaEstimate
import org.locationlab.androidemulator.domain.EtaStatus
import org.locationlab.androidemulator.domain.FrameIdentity
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpsFix
import org.locationlab.androidemulator.domain.KinematicFrame
import org.locationlab.androidemulator.domain.MotionConfiguration
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.RestoreOutcome
import org.locationlab.androidemulator.domain.SensorBundle
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.SessionSnapshot
import org.locationlab.androidemulator.domain.SessionState
import org.locationlab.androidemulator.domain.SimulationMode
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.protocol.CommandEnvelope
import org.locationlab.androidemulator.protocol.CommandResult
import org.locationlab.androidemulator.protocol.DeleteGpx
import org.locationlab.androidemulator.protocol.DiagnosticsReport
import org.locationlab.androidemulator.protocol.DriveBack
import org.locationlab.androidemulator.protocol.GetDiagnostics
import org.locationlab.androidemulator.protocol.GetSnapshot
import org.locationlab.androidemulator.protocol.GpxImported
import org.locationlab.androidemulator.protocol.GpxLibrary
import org.locationlab.androidemulator.protocol.ImportGpx
import org.locationlab.androidemulator.protocol.ListGpxLibrary
import org.locationlab.androidemulator.protocol.NegotiationResult
import org.locationlab.androidemulator.protocol.Pause
import org.locationlab.androidemulator.protocol.PlaceResults
import org.locationlab.androidemulator.protocol.PreviewRoute
import org.locationlab.androidemulator.protocol.ProtocolVersion
import org.locationlab.androidemulator.protocol.RestoreLocation
import org.locationlab.androidemulator.protocol.ResultStatus
import org.locationlab.androidemulator.protocol.Resume
import org.locationlab.androidemulator.protocol.SearchPlaces
import org.locationlab.androidemulator.protocol.SetMotionProfile
import org.locationlab.androidemulator.protocol.SetNoiseProfile
import org.locationlab.androidemulator.protocol.SetPlaybackRate
import org.locationlab.androidemulator.protocol.SetSensorsEnabled
import org.locationlab.androidemulator.protocol.StartDrive
import org.locationlab.androidemulator.protocol.StartGpx
import org.locationlab.androidemulator.protocol.StartHold
import org.locationlab.androidemulator.protocol.negotiate
import java.util.Base64
import java.util.LinkedHashMap
import java.util.UUID

/**
 * Serialized command processor and authoritative session state machine.
 *
 * Enforces:
 * - Strict [SessionState.canTransitionTo] transitions.
 * - Unresolved restore blocking (new sessions cannot start until restore is established).
 * - Generation and timeline revision fencing.
 * - Frame-boundary [MotionProfile] switching.
 * - Drive Back automatic restore on arrival.
 * - Active-session GPX delete protection.
 */
class SessionCoordinator(
    private val scope: CoroutineScope,
    private val transport: EmulatorTransport,
    private val journal: RecoveryJournal,
    private val gpxRepository: GpxLibraryRepository,
    private val timelineCompiler: HostTimelineCompiler = SimulationCoreTimelineCompiler(),
    private val routingGateway: HostRoutingGateway = RoutingHostGateway(),
    private val restoreStrategy: SensorRestoreStrategy = PhysicalModelRestoreStrategy(),
    private val restoreCoordinator: RestoreCoordinator = RestoreCoordinator(transport, journal, restoreStrategy),
    private val clock: HostClock = HostClock.SYSTEM,
    private val developerBaselineFallback: GeoCoordinate? = null,
    private val onSnapshotUpdated: (SessionSnapshot) -> Unit = {},
    private val autoSchedule: Boolean = false,
) {
    private val mutex = Mutex()
    private val readbackTracker = ChannelReadbackTracker(clock)

    private var state: SessionState = SessionState.DISCONNECTED
    private var emulatorIdentity: EmulatorIdentity? = null
    private var capabilities: EmulatorCapabilities? = null
    private var currentIdentity: SessionIdentity? = null
    private var activeBaseline: BaselineCapture? = null
    private var activeMode: SimulationMode? = null
    private var activeMotion: MotionConfiguration? = null
    private var pendingMotionUpdate: MotionConfiguration? = null
    private var requestedRate: PlaybackRate = PlaybackRate.ONE_X
    private var activeTimeline: HostTimeline? = null
    private var activeSourceLibraryId: String? = null
    private var executionTimeSeconds: Double = 0.0
    private var frameSequence: Long = 0L
    private var lastPlannedFrame: KinematicFrame? = null
    private var lastRestoreOutcome: RestoreOutcome? = null
    private var elapsedSinceLastGpsSeconds: Double = 0.0
    private var forceNextGpsEmit: Boolean = true
    private var lastSnapshotEmittedNanos: Long = Long.MIN_VALUE

    private var schedulerJob: Job? = null
    private val frameDispatcher: FrameDispatcher = FrameDispatcher(
        scope = scope,
        transport = transport,
        currentIdentityProvider = { currentIdentity },
        clock = clock,
        onReceipts = { receipts -> readbackTracker.recordReceipts(receipts) },
        onSafetyPause = { _ -> onDispatchStall() },
    )

    // Bounded idempotency cache for requestIds
    private val completedRequests = object : LinkedHashMap<String, CommandResult>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CommandResult>?): Boolean = size > 128
    }

    fun activeLibraryIds(): Set<String> = activeSourceLibraryId?.let(::setOf) ?: emptySet()

    suspend fun currentState(): SessionState = mutex.withLock { state }

    suspend fun currentSnapshot(): SessionSnapshot = mutex.withLock { buildSnapshotLocked() }

    /**
     * Connects to a discovered emulator identity, probes capabilities, and checks the recovery journal.
     */
    suspend fun connect(identity: EmulatorIdentity): SessionSnapshot = mutex.withLock {
        if (state == SessionState.DISCONNECTED) {
            transitionToLocked(SessionState.DISCOVERING)
        }
        emulatorIdentity = identity
        capabilities = transport.probe(identity)

        val existingRecord = journal.load()
        if (existingRecord != null && existingRecord.unresolved) {
            currentIdentity = existingRecord.sessionIdentity
            activeBaseline = BaselineCapture(
                baseline = existingRecord.startingBaseline,
                physicalModel = existingRecord.physicalModel?.toCaptured(),
            )
            lastRestoreOutcome = existingRecord.restoreOutcome
            // Force RESTORE_REQUIRED when an unresolved journal record exists
            state = SessionState.RESTORE_REQUIRED
        } else {
            if (state.canTransitionTo(SessionState.READY)) {
                transitionToLocked(SessionState.READY)
            } else {
                state = SessionState.READY
            }
        }
        val snap = buildSnapshotLocked()
        onSnapshotUpdated(snap)
        snap
    }

    /**
     * Handles an emulator restart or PID reuse detected by [AvdDiscovery].
     */
    suspend fun onEmulatorRestartDetected(newIdentity: EmulatorIdentity): SessionSnapshot = mutex.withLock {
        stopSchedulerLocked()
        frameDispatcher.setAccepting(false)
        emulatorIdentity = newIdentity
        if (state.isActiveSimulation || state == SessionState.PREPARING) {
            transitionToLocked(SessionState.RESTORE_REQUIRED)
        } else if (state == SessionState.READY) {
            transitionToLocked(SessionState.DISCONNECTED)
        }
        val snap = buildSnapshotLocked()
        onSnapshotUpdated(snap)
        snap
    }

    /**
     * Handles a transport disconnect. Immediately invalidates dispatch and enters RECONNECTING.
     */
    suspend fun onTransportDisconnected(): SessionSnapshot = mutex.withLock {
        stopSchedulerLocked()
        frameDispatcher.setAccepting(false)
        if (state.isActiveSimulation) {
            transitionToLocked(SessionState.RECONNECTING)
        } else if (state.canTransitionTo(SessionState.DISCONNECTED)) {
            transitionToLocked(SessionState.DISCONNECTED)
        }
        val snap = buildSnapshotLocked()
        onSnapshotUpdated(snap)
        snap
    }

    /**
     * Advances one simulation frame at [dtSeconds], applying any queued [MotionProfile]
     * switch cleanly at the frame boundary, and dispatching to [FrameDispatcher].
     * Exposed so both the periodic scheduler and deterministic unit tests can drive frames.
     */
    suspend fun stepSimulationFrame(dtSeconds: Double): Boolean {
        val (bundle, arrivedDriveBack, snapshotToEmit) = mutex.withLock {
            if (state != SessionState.RUNNING && state != SessionState.HOLDING && state != SessionState.DRIVING_BACK) {
                return false
            }
            val identity = currentIdentity ?: return false
            val timeline = activeTimeline ?: return false

            // Apply pending MotionProfile switch at frame boundary
            val pending = pendingMotionUpdate
            if (pending != null) {
                activeMotion = pending
                pendingMotionUpdate = null
                currentIdentity = identity.nextRevision()
            }
            val effectiveIdentity = currentIdentity ?: return false
            val motion = activeMotion ?: return false

            val clampedStepDt = dtSeconds.coerceAtLeast(0.0)
            if (state == SessionState.RUNNING || state == SessionState.DRIVING_BACK) {
                val advance = if (timeline.managesPlaybackRateInternally) {
                    clampedStepDt
                } else {
                    clampedStepDt * requestedRate.multiplier
                }
                executionTimeSeconds += advance
            }
            elapsedSinceLastGpsSeconds += clampedStepDt

            val frame = timeline.sample(executionTimeSeconds)
            lastPlannedFrame = frame

            val totalDur = timeline.totalDurationSeconds
            val reachedEnd = totalDur != null && executionTimeSeconds >= totalDur
            var shouldAutoRestore = false
            var stateChanged = false

            if (reachedEnd) {
                if (state == SessionState.RUNNING) {
                    transitionToLocked(SessionState.HOLDING)
                    stateChanged = true
                } else if (state == SessionState.DRIVING_BACK) {
                    shouldAutoRestore = true
                }
            }

            val seq = frameSequence++
            val nowNanos = clock.nanoTime().coerceAtLeast(0L)
            val frameId = FrameIdentity(
                session = effectiveIdentity,
                sequence = seq,
                plannedHostTimeNanos = nowNanos,
            )
            val remainingSeconds = totalDur?.let { (it - executionTimeSeconds).coerceAtLeast(0.0) }
            val shouldEmitGps = seq == 0L ||
                forceNextGpsEmit ||
                shouldAutoRestore ||
                elapsedSinceLastGpsSeconds >= (GPS_EMISSION_INTERVAL_SECONDS - GPS_EMISSION_EPSILON_SECONDS)
            val gpsFix = if (shouldEmitGps) {
                elapsedSinceLastGpsSeconds = 0.0
                forceNextGpsEmit = false
                timeline.observeGps(
                    frame = frame,
                    motion = motion,
                    isHolding = state == SessionState.HOLDING,
                    remainingSeconds = remainingSeconds,
                )
            } else {
                null
            }
            val raw = if (motion.syntheticSensorsEnabled) {
                timeline.synthesizeSensors(frame, motion)
            } else {
                null
            }
            val bundle = if (gpsFix != null || raw != null) {
                SensorBundle(frame = frameId, gps = gpsFix, raw = raw)
            } else {
                null
            }
            val shouldEmitSnapshot = autoSchedule && (
                seq == 0L ||
                    stateChanged ||
                    lastSnapshotEmittedNanos == Long.MIN_VALUE ||
                    (nowNanos - lastSnapshotEmittedNanos) >= SNAPSHOT_THROTTLE_INTERVAL_NANOS
                )
            val snap = if (shouldEmitSnapshot) {
                lastSnapshotEmittedNanos = nowNanos
                buildSnapshotLocked()
            } else {
                null
            }
            Triple(bundle, shouldAutoRestore, snap)
        }

        bundle?.let { frameDispatcher.submit(it) }
        snapshotToEmit?.let(onSnapshotUpdated)

        if (arrivedDriveBack) {
            // Drive Back alone automatically restores and releases control on arrival
            executeRestoreLockedWithMutex()
        }
        return true
    }

    suspend fun handleCommand(envelope: CommandEnvelope): CommandResult = mutex.withLock {
        // Check protocol negotiation
        when (val neg = negotiate(ProtocolVersion.CURRENT, envelope.protocolVersion)) {
            is NegotiationResult.Incompatible -> return@withLock CommandResult(
                requestId = envelope.requestId,
                status = ResultStatus.UNSUPPORTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "PROTOCOL_INCOMPATIBLE",
                message = neg.reason,
            )
            is NegotiationResult.Compatible -> Unit
        }

        // Idempotent replay for identical requestId
        completedRequests[envelope.requestId]?.let { cached ->
            return@withLock cached
        }

        // Generation / revision fencing (skip for read-only / library / restore commands if not supplied)
        val curId = currentIdentity
        if (envelope.sessionGeneration != null && curId != null && envelope.sessionGeneration != curId.generation) {
            return@withLock CommandResult(
                requestId = envelope.requestId,
                status = ResultStatus.STALE_GENERATION,
                snapshot = buildSnapshotLocked(),
                errorCode = "STALE_GENERATION",
                message = "Expected generation ${curId.generation}, got ${envelope.sessionGeneration}.",
            )
        }
        if (envelope.expectedTimelineRevision != null && curId != null && envelope.expectedTimelineRevision != curId.timelineRevision) {
            return@withLock CommandResult(
                requestId = envelope.requestId,
                status = ResultStatus.STALE_REVISION,
                snapshot = buildSnapshotLocked(),
                errorCode = "STALE_REVISION",
                message = "Expected revision ${curId.timelineRevision}, got ${envelope.expectedTimelineRevision}.",
            )
        }

        val result = when (val cmd = envelope.command) {
            is StartHold -> handleStartSimulationLocked(envelope.requestId, cmd.toSimulationRequest())
            is StartDrive -> handleStartSimulationLocked(envelope.requestId, cmd.toSimulationRequest())
            is StartGpx -> handleStartSimulationLocked(envelope.requestId, cmd.toSimulationRequest())
            Pause -> handlePauseLocked(envelope.requestId)
            Resume -> handleResumeLocked(envelope.requestId)
            is SetPlaybackRate -> handleSetPlaybackRateLocked(envelope.requestId, cmd.rate)
            is SetMotionProfile -> handleSetMotionProfileLocked(envelope.requestId, cmd)
            is SetSensorsEnabled -> handleSetSensorsEnabledLocked(envelope.requestId, cmd.enabled)
            is SetNoiseProfile -> handleSetNoiseProfileLocked(envelope.requestId, cmd.noise)
            DriveBack -> handleDriveBackLocked(envelope.requestId)
            RestoreLocation -> handleRestoreLocked(envelope.requestId)
            is ImportGpx -> handleImportGpxLocked(envelope.requestId, cmd)
            is DeleteGpx -> handleDeleteGpxLocked(envelope.requestId, cmd)
            ListGpxLibrary -> CommandResult(
                requestId = envelope.requestId,
                status = ResultStatus.OK,
                snapshot = buildSnapshotLocked(),
                payload = GpxLibrary(gpxRepository.listItems()),
            )
            is SearchPlaces -> {
                val results = routingGateway.searchPlaces(cmd.query, cmd.near, cmd.limit)
                CommandResult(
                    requestId = envelope.requestId,
                    status = ResultStatus.OK,
                    snapshot = buildSnapshotLocked(),
                    payload = PlaceResults(results),
                )
            }
            is PreviewRoute -> {
                val preview = routingGateway.previewRoute(cmd.origin, cmd.destination, cmd.profile)
                CommandResult(
                    requestId = envelope.requestId,
                    status = ResultStatus.OK,
                    snapshot = buildSnapshotLocked(),
                    payload = preview,
                )
            }
            GetSnapshot -> CommandResult(
                requestId = envelope.requestId,
                status = ResultStatus.OK,
                snapshot = buildSnapshotLocked(),
            )
            GetDiagnostics -> CommandResult(
                requestId = envelope.requestId,
                status = ResultStatus.OK,
                snapshot = buildSnapshotLocked(),
                payload = DiagnosticsReport(
                    capabilities = capabilities,
                    entries = mapOf(
                        "state" to state.name,
                        "emulatorEpoch" to (emulatorIdentity?.emulatorEpoch ?: "none"),
                        "dispatchedBundles" to frameDispatcher.metrics().dispatchedBundles.toString(),
                        "coalescedBundles" to frameDispatcher.metrics().coalescedBundles.toString(),
                        "droppedStaleBundles" to frameDispatcher.metrics().droppedStaleBundles.toString(),
                        "unresolvedJournal" to journal.hasUnresolvedRestore().toString(),
                    ),
                ),
            )
        }

        completedRequests[envelope.requestId] = result
        result.snapshot?.let(onSnapshotUpdated)
        result
    }

    private suspend fun handleStartSimulationLocked(
        requestId: String,
        request: org.locationlab.androidemulator.domain.SimulationRequest,
    ): CommandResult {
        if (journal.hasUnresolvedRestore() || state == SessionState.RESTORE_REQUIRED || state == SessionState.RESTORE_UNCONFIRMED) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.RESTORE_UNRESOLVED,
                snapshot = buildSnapshotLocked(),
                errorCode = "RESTORE_UNRESOLVED",
                message = "Previous session restore is unresolved. Run Restore Location before starting a new session.",
            )
        }

        val emu = emulatorIdentity
        val caps = capabilities
        if (emu == null || caps == null || state == SessionState.DISCONNECTED || state == SessionState.DISCOVERING) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.REJECTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "EMULATOR_NOT_READY",
                message = "No emulator connected and ready.",
            )
        }

        if (state == SessionState.RESTORED) {
            transitionToLocked(SessionState.READY)
        }

        if (state != SessionState.READY) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.BUSY,
                snapshot = buildSnapshotLocked(),
                errorCode = "SESSION_ALREADY_ACTIVE",
                message = "Cannot start a new session from state $state.",
            )
        }

        if (request.motion.syntheticSensorsEnabled && !caps.supportsFullSyntheticSensors) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.UNSUPPORTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "SENSORS_UNSUPPORTED",
                message = "Emulator does not support qualified full synthetic sensors.",
            )
        }

        transitionToLocked(SessionState.PREPARING)

        val gpxBytes = when (val src = request.source) {
            is org.locationlab.androidemulator.domain.SimulationSource.GpxReplay -> {
                gpxRepository.readContentBytes(src.libraryId) ?: run {
                    transitionToLocked(SessionState.READY)
                    return CommandResult(
                        requestId = requestId,
                        status = ResultStatus.REJECTED,
                        snapshot = buildSnapshotLocked(),
                        errorCode = "GPX_NOT_FOUND",
                        message = "GPX library item '${src.libraryId}' not found.",
                    )
                }
            }
            else -> null
        }

        val captured = restoreStrategy.captureBaseline(
            transport = transport,
            capabilities = caps,
            developerEstablishedFallback = developerBaselineFallback,
        )
        if (captured == null) {
            transitionToLocked(SessionState.READY)
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.REJECTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "BASELINE_UNAVAILABLE",
                message = "Could not capture a valid pre-session starting location baseline.",
            )
        }

        val timeline = try {
            timelineCompiler.compile(request, captured.baseline, gpxBytes)
        } catch (e: Exception) {
            transitionToLocked(SessionState.READY)
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.REJECTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "TIMELINE_COMPILE_FAILED",
                message = e.message ?: "Failed to compile timeline.",
            )
        }

        val sessionId = SessionIdentity(
            sessionId = "sess-${UUID.randomUUID()}",
            emulatorEpoch = emu.emulatorEpoch,
            generation = 1L,
            timelineRevision = 1L,
        )

        // Write durable unresolved marker atomically BEFORE any emulator write
        journal.beginSession(
            sessionIdentity = sessionId,
            emulatorIdentity = emu,
            startingBaseline = captured.baseline,
            physicalModel = captured.physicalModel,
            sensorsWereActive = request.motion.syntheticSensorsEnabled,
        )

        currentIdentity = sessionId
        activeBaseline = captured
        activeMode = request.mode
        activeMotion = request.motion
        pendingMotionUpdate = null
        requestedRate = request.playbackRate
        activeTimeline = timeline
        activeSourceLibraryId = timeline.sourceLibraryId
        executionTimeSeconds = 0.0
        frameSequence = 0L
        lastRestoreOutcome = null
        elapsedSinceLastGpsSeconds = 0.0
        forceNextGpsEmit = true
        lastSnapshotEmittedNanos = Long.MIN_VALUE
        frameDispatcher.setAccepting(true)

        val targetState = if (timeline.isHoldOnly) SessionState.HOLDING else SessionState.RUNNING
        transitionToLocked(targetState)
        startSchedulerLocked()

        return CommandResult(
            requestId = requestId,
            status = ResultStatus.OK,
            snapshot = buildSnapshotLocked(),
        )
    }

    private fun handlePauseLocked(requestId: String): CommandResult {
        if (state != SessionState.RUNNING && state != SessionState.DRIVING_BACK) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.REJECTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "INVALID_STATE_FOR_PAUSE",
                message = "Cannot pause from state $state.",
            )
        }
        transitionToLocked(SessionState.PAUSED)
        stopSchedulerLocked()
        return CommandResult(requestId = requestId, status = ResultStatus.OK, snapshot = buildSnapshotLocked())
    }

    private fun handleResumeLocked(requestId: String): CommandResult {
        if (state != SessionState.PAUSED) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.REJECTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "INVALID_STATE_FOR_RESUME",
                message = "Cannot resume from state $state.",
            )
        }
        transitionToLocked(SessionState.RUNNING)
        startSchedulerLocked()
        return CommandResult(requestId = requestId, status = ResultStatus.OK, snapshot = buildSnapshotLocked())
    }

    private fun handleSetPlaybackRateLocked(requestId: String, rate: PlaybackRate): CommandResult {
        if (!state.isActiveSimulation) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.REJECTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "NO_ACTIVE_SESSION",
                message = "Playback rate can only be changed during an active session.",
            )
        }
        requestedRate = rate
        activeTimeline = activeTimeline?.withPlaybackRate(executionTimeSeconds, rate)
        currentIdentity = currentIdentity?.nextRevision()
        currentIdentity?.let { journal.updateActiveSession(it) }
        return CommandResult(requestId = requestId, status = ResultStatus.OK, snapshot = buildSnapshotLocked())
    }

    private fun handleSetMotionProfileLocked(requestId: String, cmd: SetMotionProfile): CommandResult {
        val mount = cmd.mount ?: cmd.profile.defaults.defaultMount
        if (!cmd.profile.supports(mount)) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.REJECTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "UNSUPPORTED_MOUNT",
                message = "Profile ${cmd.profile} does not support mount $mount.",
            )
        }
        val currentMotion = activeMotion
        if (state.isActiveSimulation && currentMotion != null) {
            // Queue for frame-boundary application
            pendingMotionUpdate = currentMotion.copy(profile = cmd.profile, mount = mount)
            return CommandResult(requestId = requestId, status = ResultStatus.OK, snapshot = buildSnapshotLocked())
        }
        if (state == SessionState.READY || state == SessionState.RESTORED) {
            activeMotion = (currentMotion ?: MotionConfiguration(profile = cmd.profile, mount = mount))
                .copy(profile = cmd.profile, mount = mount)
            return CommandResult(requestId = requestId, status = ResultStatus.OK, snapshot = buildSnapshotLocked())
        }
        return CommandResult(
            requestId = requestId,
            status = ResultStatus.REJECTED,
            snapshot = buildSnapshotLocked(),
            errorCode = "NO_ACTIVE_SESSION",
            message = "Motion profile can only be changed when ready or during an active session.",
        )
    }

    private fun handleSetSensorsEnabledLocked(requestId: String, enabled: Boolean): CommandResult {
        val currentMotion = activeMotion
        if (!state.isActiveSimulation || currentMotion == null) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.REJECTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "NO_ACTIVE_SESSION",
                message = "Sensors toggle requires an active session.",
            )
        }
        if (enabled && capabilities?.supportsFullSyntheticSensors != true) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.UNSUPPORTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "SENSORS_UNSUPPORTED",
                message = "Emulator does not support qualified synthetic sensors.",
            )
        }
        activeMotion = currentMotion.copy(syntheticSensorsEnabled = enabled)
        if (enabled) {
            currentIdentity?.let { journal.updateActiveSession(it, sensorsWereActive = true) }
        }
        return CommandResult(requestId = requestId, status = ResultStatus.OK, snapshot = buildSnapshotLocked())
    }

    private fun handleSetNoiseProfileLocked(requestId: String, noise: org.locationlab.androidemulator.domain.NoiseProfile): CommandResult {
        val currentMotion = activeMotion
        if (!state.isActiveSimulation || currentMotion == null) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.REJECTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "NO_ACTIVE_SESSION",
                message = "Noise profile requires an active session.",
            )
        }
        activeMotion = currentMotion.copy(noise = noise)
        return CommandResult(requestId = requestId, status = ResultStatus.OK, snapshot = buildSnapshotLocked())
    }

    private suspend fun handleDriveBackLocked(requestId: String): CommandResult {
        if (state !in setOf(SessionState.RUNNING, SessionState.PAUSED, SessionState.HOLDING)) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.REJECTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "INVALID_STATE_FOR_DRIVE_BACK",
                message = "Drive Back is not available from state $state.",
            )
        }
        val baseline = activeBaseline?.baseline ?: return CommandResult(
            requestId = requestId,
            status = ResultStatus.FAILED,
            snapshot = buildSnapshotLocked(),
            errorCode = "MISSING_BASELINE",
            message = "No starting baseline available for Drive Back.",
        )
        val motion = activeMotion ?: return CommandResult(
            requestId = requestId,
            status = ResultStatus.FAILED,
            snapshot = buildSnapshotLocked(),
            errorCode = "MISSING_MOTION",
            message = "No active motion configuration.",
        )
        val fromPos = lastPlannedFrame?.position ?: baseline.coordinate
        val driveBackTimeline = try {
            timelineCompiler.compileDriveBack(
                fromPosition = fromPos,
                toBaseline = baseline,
                motion = motion,
                maxSpeed = motion.profile.defaults.defaultMaxSpeed.takeIf { it.metersPerSecond > 0.0 }
                    ?: Speed.fromKilometersPerHour(58.0),
                currentTimeline = activeTimeline,
                currentExecutionTimeSeconds = executionTimeSeconds,
            )
        } catch (e: Exception) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.FAILED,
                snapshot = buildSnapshotLocked(),
                errorCode = "DRIVE_BACK_COMPILE_FAILED",
                message = e.message ?: "Failed to compile Drive Back timeline.",
            )
        }
        activeTimeline = driveBackTimeline
        executionTimeSeconds = driveBackTimeline.initialExecutionTimeSeconds
        currentIdentity = currentIdentity?.nextRevision()
        currentIdentity?.let { journal.updateActiveSession(it) }
        transitionToLocked(SessionState.DRIVING_BACK)
        startSchedulerLocked()
        return CommandResult(requestId = requestId, status = ResultStatus.OK, snapshot = buildSnapshotLocked())
    }

    private suspend fun handleRestoreLocked(requestId: String): CommandResult {
        val record = journal.load()
        val baselineCapture = activeBaseline ?: record?.let {
            BaselineCapture(it.startingBaseline, it.physicalModel?.toCaptured())
        }
        val identity = currentIdentity ?: record?.sessionIdentity

        if (baselineCapture == null || identity == null) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.REJECTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "NOTHING_TO_RESTORE",
                message = "No active or unresolved session to restore.",
            )
        }

        if (!state.canTransitionTo(SessionState.RESTORING) && state != SessionState.RESTORING) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.REJECTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "INVALID_STATE_FOR_RESTORE",
                message = "Cannot restore from state $state.",
            )
        }

        val outcome = runRestoreTransactionLocked(
            identity = identity,
            baselineCapture = baselineCapture,
            sensorsWereActive = record?.sensorsWereActive ?: (activeMotion?.syntheticSensorsEnabled == true),
        )
        val status = if (outcome.isFullyRestored) ResultStatus.OK else ResultStatus.FAILED
        return CommandResult(
            requestId = requestId,
            status = status,
            snapshot = buildSnapshotLocked(),
            errorCode = if (outcome.isFullyRestored) null else "RESTORE_UNCONFIRMED",
            message = if (outcome.isFullyRestored) null else outcome.residualUncertainty.joinToString("; "),
        )
    }

    private suspend fun executeRestoreLockedWithMutex() {
        mutex.withLock {
            val record = journal.load()
            val baselineCapture = activeBaseline ?: record?.let {
                BaselineCapture(it.startingBaseline, it.physicalModel?.toCaptured())
            } ?: return
            val identity = currentIdentity ?: record?.sessionIdentity ?: return
            if (state.canTransitionTo(SessionState.RESTORING)) {
                runRestoreTransactionLocked(
                    identity = identity,
                    baselineCapture = baselineCapture,
                    sensorsWereActive = record?.sensorsWereActive ?: (activeMotion?.syntheticSensorsEnabled == true),
                )
            }
            onSnapshotUpdated(buildSnapshotLocked())
        }
    }

    private suspend fun runRestoreTransactionLocked(
        identity: SessionIdentity,
        baselineCapture: BaselineCapture,
        sensorsWereActive: Boolean,
    ): RestoreOutcome {
        stopSchedulerLocked()
        if (state != SessionState.RESTORING) {
            transitionToLocked(SessionState.RESTORING)
        }

        val outcome = restoreCoordinator.executeRestore(
            currentIdentity = identity,
            baseline = baselineCapture.baseline,
            physicalModel = baselineCapture.physicalModel,
            sensorsWereActive = sensorsWereActive,
            frameDispatcher = frameDispatcher,
            onGenerationIncremented = { nextId -> currentIdentity = nextId },
        )

        lastRestoreOutcome = outcome
        activeTimeline = null
        activeSourceLibraryId = null
        pendingMotionUpdate = null
        lastPlannedFrame = null

        transitionToLocked(outcome.resultingState)
        return outcome
    }

    private fun handleImportGpxLocked(requestId: String, cmd: ImportGpx): CommandResult {
        val bytes = try {
            Base64.getDecoder().decode(cmd.contentBase64)
        } catch (e: IllegalArgumentException) {
            return CommandResult(
                requestId = requestId,
                status = ResultStatus.REJECTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "INVALID_BASE64",
                message = "Invalid base64 GPX payload.",
            )
        }
        return try {
            val imported = gpxRepository.importGpx(cmd.displayName, bytes)
            CommandResult(
                requestId = requestId,
                status = ResultStatus.OK,
                snapshot = buildSnapshotLocked(),
                payload = GpxImported(item = imported.item, duplicate = imported.duplicate),
            )
        } catch (e: GpxValidationException) {
            CommandResult(
                requestId = requestId,
                status = ResultStatus.REJECTED,
                snapshot = buildSnapshotLocked(),
                errorCode = "GPX_VALIDATION_FAILED",
                message = e.message,
            )
        }
    }

    private fun handleDeleteGpxLocked(requestId: String, cmd: DeleteGpx): CommandResult {
        return try {
            val deleted = gpxRepository.deleteItem(cmd.libraryId, activeLibraryIds())
            if (deleted) {
                CommandResult(
                    requestId = requestId,
                    status = ResultStatus.OK,
                    snapshot = buildSnapshotLocked(),
                    payload = GpxLibrary(gpxRepository.listItems()),
                )
            } else {
                CommandResult(
                    requestId = requestId,
                    status = ResultStatus.REJECTED,
                    snapshot = buildSnapshotLocked(),
                    errorCode = "GPX_NOT_FOUND",
                    message = "GPX item '${cmd.libraryId}' does not exist.",
                )
            }
        } catch (e: GpxItemInUseException) {
            CommandResult(
                requestId = requestId,
                status = ResultStatus.BUSY,
                snapshot = buildSnapshotLocked(),
                errorCode = "GPX_IN_USE",
                message = e.message,
            )
        }
    }

    private suspend fun onDispatchStall() {
        mutex.withLock {
            if (state == SessionState.RUNNING || state == SessionState.DRIVING_BACK) {
                transitionToLocked(SessionState.PAUSED)
                onSnapshotUpdated(buildSnapshotLocked())
            }
        }
    }

    private fun startSchedulerLocked() {
        if (!autoSchedule) return
        stopSchedulerLocked()
        schedulerJob = scope.launch(Dispatchers.Default) {
            // Dispatch frame 0 immediately so Hold/Drive GPS lands right away.
            if (!stepSimulationFrame(0.0)) return@launch
            var lastTickNanos = clock.nanoTime()
            var nextTickNanos = lastTickNanos + SCHEDULER_PERIOD_NANOS
            while (isActive) {
                val nowBeforeDelay = clock.nanoTime()
                val waitNanos = nextTickNanos - nowBeforeDelay
                if (waitNanos > 0L) {
                    clock.delayNanos(waitNanos)
                }
                val tickNanos = clock.nanoTime()
                val dt = ((tickNanos - lastTickNanos).coerceAtLeast(1_000_000L) / 1_000_000_000.0)
                    .coerceIn(MIN_SCHEDULER_DT_SECONDS, MAX_SCHEDULER_DT_SECONDS)
                lastTickNanos = tickNanos

                // Drift-compensated next boundary; coalesce missed ticks instead of burst catch-up.
                nextTickNanos += SCHEDULER_PERIOD_NANOS
                if (nextTickNanos <= tickNanos) {
                    val skipped = (tickNanos - nextTickNanos) / SCHEDULER_PERIOD_NANOS + 1L
                    nextTickNanos += skipped * SCHEDULER_PERIOD_NANOS
                }

                if (!stepSimulationFrame(dt)) break
            }
        }
    }

    private fun stopSchedulerLocked() {
        schedulerJob?.cancel()
        schedulerJob = null
    }

    private fun transitionToLocked(next: SessionState) {
        check(state.canTransitionTo(next)) {
            "Illegal SessionState transition: $state -> $next"
        }
        state = next
        if (next == SessionState.RUNNING || next == SessionState.HOLDING || next == SessionState.DRIVING_BACK) {
            forceNextGpsEmit = true
            elapsedSinceLastGpsSeconds = 0.0
        }
    }

    private fun buildSnapshotLocked(): SessionSnapshot {
        val now = clock.nanoTime().coerceAtLeast(0L)
        val timeline = activeTimeline
        val eta = when (state) {
            SessionState.RUNNING, SessionState.DRIVING_BACK -> {
                timeline?.etaAt(executionTimeSeconds, isPaused = false, fallbackRate = requestedRate)
                    ?: EtaEstimate(EtaStatus.NOT_APPLICABLE, null)
            }
            SessionState.PAUSED -> {
                timeline?.etaAt(executionTimeSeconds, isPaused = true, fallbackRate = requestedRate)
                    ?: EtaEstimate(EtaStatus.NOT_APPLICABLE, null)
            }
            SessionState.HOLDING -> EtaEstimate(EtaStatus.ARRIVED, null)
            else -> EtaEstimate(EtaStatus.NOT_APPLICABLE, null)
        }

        return SessionSnapshot(
            state = state,
            capturedAtHostNanos = now,
            identity = currentIdentity,
            mode = activeMode,
            motion = activeMotion,
            requestedRate = if (state.isActiveSimulation) requestedRate else null,
            effectiveRateMultiplier = if (state.isActiveSimulation) {
                timeline?.effectiveRateMultiplier ?: requestedRate.multiplier
            } else {
                null
            },
            rateLimited = if (state.isActiveSimulation) (timeline?.rateLimited == true) else false,
            plannedFrame = lastPlannedFrame,
            latestReceipts = readbackTracker.latestReceipts(),
            readbacks = readbackTracker.latestReadbacks(),
            observations = readbackTracker.latestObservations(),
            channelAges = readbackTracker.computeAges(now),
            eta = eta,
            restoreOutcome = lastRestoreOutcome,
        )
    }

    companion object {
        const val SCHEDULER_RATE_HZ: Double = 50.0
        const val SCHEDULER_PERIOD_NANOS: Long = 20_000_000L
        const val MIN_SCHEDULER_DT_SECONDS: Double = 0.005
        const val MAX_SCHEDULER_DT_SECONDS: Double = 0.1
        const val GPS_EMISSION_INTERVAL_SECONDS: Double = 1.0
        private const val GPS_EMISSION_EPSILON_SECONDS: Double = 1e-6
        const val SNAPSHOT_THROTTLE_INTERVAL_NANOS: Long = 200_000_000L
    }
}
