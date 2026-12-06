import Foundation
import LocationContracts

private enum RuntimePolicy {
    static let cadenceNanoseconds: UInt64 = 500_000_000
    static let schedulerStallNanoseconds: UInt64 = 5_000_000_000
    static let prepareTimeoutNanoseconds: UInt64 = 15_000_000_000
    static let setTimeoutNanoseconds: UInt64 = 3_000_000_000
    static let clearTimeoutNanoseconds: UInt64 = 3_000_000_000
    static let disconnectTimeoutNanoseconds: UInt64 = 2_000_000_000
    static let drainTimeoutNanoseconds: UInt64 = 3_000_000_000
    static let recoveryInitialBackoffNanoseconds: UInt64 = 1_000_000_000
    static let recoveryMaximumBackoffNanoseconds: UInt64 = 15_000_000_000
    static let recoveryBudgetNanoseconds: UInt64 = 600_000_000_000
    static let stationaryReassertNanoseconds: UInt64 = 3_000_000_000
}

/// Actor implementing monotonic playback, explicit lifecycle transitions and truthful receipts.
public actor SessionRunner: SessionControlling {
    private struct PendingWrite: Sendable {
        let generation: UInt64
        let frame: PlaybackFrame
        let endpoint: Bool
        let heartbeat: Bool
    }

    private struct ActiveWrite: Sendable {
        let token: UInt64
        let sequence: UInt64
        let generation: UInt64
        let frame: PlaybackFrame
        let endpoint: Bool
        let heartbeat: Bool
    }

    private let clock: any MonotonicClock
    private let backend: any LocationBackend

    private var phase: SessionPhase = .idle
    private var generation: UInt64 = 0
    private var timelineRevision: UInt64 = 0
    private var timeline: Timeline?
    private var legIndex = 0
    private var playbackRate: Double = 1
    private var elapsedAnchorSeconds = 0.0
    private var monotonicOriginNanoseconds: UInt64?
    private var lastSchedulerWakeNanoseconds: UInt64?
    private var plannedFrame: PlaybackFrame?
    private var safeFrame: PlaybackFrame?
    private var lastAcknowledgedCoordinate: Coordinate?
    private var lastAcknowledgedSequence: UInt64?
    private var capabilities: BackendCapabilities?
    private var backendPrepared = false
    private var possibleServiceEffects = false
    private var channelQuarantined = false
    private var isPreviewOnly = false
    private var stopOutcome: StopOutcome?
    private var message: String?

    private var producerTask: Task<Void, Never>?
    private var producerActive = false
    private var pendingWrite: PendingWrite?
    private var activeWrite: ActiveWrite?
    private var writerTask: Task<Void, Never>?
    private var writerRunning = false
    private var writerEpoch: UInt64 = 0
    private var writeToken: UInt64 = 0
    private var nextSequence: UInt64 = 0
    private var pauseInProgress = false
    // Startup and boundary writes must be drained just like the periodic writer.
    private var controlTask: Task<Void, Error>?
    private var activeStopTask: Task<StopOutcome, Never>?
    private var lastStopOutcome: StopOutcome?
    private var healthTask: Task<Void, Never>?
    private var heartbeatTask: Task<Void, Never>?
    private var recoveryTask: Task<Void, Never>?
    private var recoveryAutoResume = false
    private var stoppedDuringRecovery = false
    private var recoveryRequired: Bool

    deinit {
        producerTask?.cancel()
        writerTask?.cancel()
        controlTask?.cancel()
        healthTask?.cancel()
        heartbeatTask?.cancel()
        recoveryTask?.cancel()
        activeStopTask?.cancel()
    }

    public init(clock: any MonotonicClock, backend: any LocationBackend) {
        self.clock = clock
        self.backend = backend
        recoveryRequired = false
    }

    /// Recovery-only startup state. No device or network operation happens during initialization.
    public init(clock: any MonotonicClock, backend: any LocationBackend, recoveryRequired: Bool) {
        self.clock = clock
        self.backend = backend
        self.recoveryRequired = recoveryRequired
        if recoveryRequired {
            phase = .unknown
            message = "A previous device session has not been reconciled."
        }
    }

    public func snapshot() async -> SessionSnapshot {
        let now = await clock.nowNanoseconds()
        // Read a coherent state only after the suspension point. In particular a
        // stop, pause or splice may have won while the clock was being read.
        var effectiveElapsed = elapsedAnchorSeconds
        var effectivePlanned = plannedFrame
        if phase == .running, !pauseInProgress,
           let timeline, legIndex < timeline.legs.count,
           let origin = monotonicOriginNanoseconds {
            let leg = timeline.legs[legIndex]
            let lastWake = lastSchedulerWakeNanoseconds ?? origin
            if producerActive && now > lastWake && now - lastWake > RuntimePolicy.schedulerStallNanoseconds {
                applySchedulerStall()
                effectiveElapsed = elapsedAnchorSeconds
                effectivePlanned = plannedFrame
            } else {
                effectiveElapsed = SessionTiming.elapsedSeconds(
                    anchorSeconds: elapsedAnchorSeconds,
                    originNanoseconds: origin,
                    nowNanoseconds: now,
                    playbackRate: playbackRate,
                    durationSeconds: leg.durationSeconds
                )
                effectivePlanned = leg.frame(at: effectiveElapsed)
            }
        }

        return SessionSnapshot(
            phase: phase,
            generation: generation,
            timelineRevision: timelineRevision,
            legIndex: legIndex,
            legElapsedSeconds: effectiveElapsed,
            planned: effectivePlanned,
            lastAcknowledgedCoordinate: lastAcknowledgedCoordinate,
            lastAcknowledgedSequence: lastAcknowledgedSequence,
            isPreviewOnly: isPreviewOnly,
            stopOutcome: stopOutcome,
            message: message
        )
    }

    public func hold(_ coordinate: Coordinate) async throws {
        try validateCanBegin()
        let frame = PlaybackFrame(
            elapsedSeconds: 0,
            coordinate: coordinate,
            distanceMeters: 0,
            modeledSpeedMPS: 0,
            modeledCourseDegrees: nil
        )
        try await beginSession(timeline: nil, firstFrame: frame, rate: 1)
    }

    public func start(_ timeline: Timeline, playbackRate requestedRate: Double) async throws {
        guard requestedRate.isFinite, (0.25...4).contains(requestedRate) else {
            throw RuntimeError.invalidPlaybackRate
        }
        guard timeline.source != .generatedDriving || requestedRate == 1 else {
            throw RuntimeError.drivingPlaybackRateUnsupported
        }
        try validateCanBegin()
        let firstFrame = timeline.legs[0].frame(at: 0)
        try await beginSession(timeline: timeline, firstFrame: firstFrame, rate: requestedRate)
    }

    public func pause() async {
        if phase == .paused, recoveryTask != nil {
            recoveryAutoResume = false
            return
        }
        guard phase == .running, !pauseInProgress else { return }
        let pauseGeneration = generation
        pauseInProgress = true
        message = "Pause is settling the active write."
        producerTask?.cancel()
        producerTask = nil
        producerActive = false
        pendingWrite = nil

        if let writerTask {
            await writerTask.value
        }

        guard generation == pauseGeneration else { return }
        pauseInProgress = false
        guard phase == .running else { return }

        let frozen = safeFrame ?? currentFrame(atSafeProgress: true)
        elapsedAnchorSeconds = frozen?.elapsedSeconds ?? 0
        plannedFrame = frozen
        monotonicOriginNanoseconds = nil
        lastSchedulerWakeNanoseconds = nil
        phase = .paused
        message = "Playback is paused."
    }

    public func resume() async throws {
        guard !pauseInProgress else { throw RuntimeError.operationInProgress }
        guard SessionTransition.canResume(from: phase) else { throw RuntimeError.invalidSessionState }
        let resumeGeneration = generation
        if recoveryTask != nil {
            recoveryAutoResume = true
            return
        }
        if timeline != nil {
            try await resumeTimedPlayback(generation: resumeGeneration, requiringRecoveryIntent: false)
            return
        }
        do {
            try await reassertHold(generation: resumeGeneration, requiringRecoveryIntent: false)
        } catch {
            guard generation == resumeGeneration, phase == .paused else { throw error }
            if isTimeoutOrInconsistent(error) { channelQuarantined = true }
            beginRecovery(generation: resumeGeneration, autoResume: true)
        }
    }

    public func confirmNextLeg() async throws {
        guard controlTask == nil else { throw RuntimeError.operationInProgress }
        guard SessionTransition.canConfirmNextLeg(from: phase) else { throw RuntimeError.invalidSessionState }
        guard let timeline, legIndex + 1 < timeline.legs.count else { throw RuntimeError.invalidSessionState }
        let confirmGeneration = generation
        let nextIndex = legIndex + 1
        let firstFrame = timeline.legs[nextIndex].frame(at: 0)
        plannedFrame = firstFrame
        message = "Starting the confirmed track segment."

        let task = Task { [self] in
            try await performConfirmation(timeline: timeline, nextIndex: nextIndex,
                                          firstFrame: firstFrame, confirmGeneration: confirmGeneration)
        }
        controlTask = task
        defer { if generation == confirmGeneration { controlTask = nil } }
        try await task.value
    }

    private func performConfirmation(timeline: Timeline, nextIndex: Int,
                                     firstFrame: PlaybackFrame, confirmGeneration: UInt64) async throws {
        guard generation == confirmGeneration, phase == .awaitingBoundaryConfirmation,
              !Task.isCancelled else { throw ContractError.cancelled }
        do {
            let sequence = try reserveSequence()
            let receipt = try await boundedOperation(
                clock: clock,
                timeoutNanoseconds: RuntimePolicy.setTimeoutNanoseconds
            ) { [backend] in
                try await backend.setCoordinate(firstFrame.coordinate, sequence: sequence)
            }
            guard generation == confirmGeneration,
                  phase == .awaitingBoundaryConfirmation,
                  legIndex + 1 == nextIndex else {
                throw ContractError.cancelled
            }
            try validate(receipt: receipt, expectedSequence: sequence)
            recordAccepted(frame: firstFrame, sequence: sequence)

            legIndex = nextIndex
            elapsedAnchorSeconds = 0
            let now = await clock.nowNanoseconds()
            guard generation == confirmGeneration, phase == .awaitingBoundaryConfirmation else { throw ContractError.cancelled }

            let leg = timeline.legs[nextIndex]
            if leg.durationSeconds == 0 {
                completeAcceptedEndpoint(finalFrame: firstFrame)
            } else {
                monotonicOriginNanoseconds = now
                lastSchedulerWakeNanoseconds = now
                phase = .running
                message = nil
                startProducer(generation: confirmGeneration, origin: now)
            }
        } catch {
            if isTimeoutOrInconsistent(error), generation == confirmGeneration || phase == .stopping {
                channelQuarantined = true
            }
            if generation == confirmGeneration, phase == .awaitingBoundaryConfirmation {
                markUnknown(message: "The confirmed segment outcome is uncertain.")
            }
            throw error
        }
    }

    public func stopAndClear() async -> StopOutcome {
        if let activeStopTask {
            return await activeStopTask.value
        }
        if phase == .stopped {
            return lastStopOutcome ?? .notActive
        }
        if phase == .idle && !recoveryRequired {
            return .notActive
        }

        beginStop()
        let task = Task { [weak self] in await self?.finishStop() ?? .unknown }
        activeStopTask = task
        return await task.value
    }

    public func drivingSpliceAnchor(leadSeconds: Double) async throws -> DrivingSpliceAnchor {
        guard leadSeconds.isFinite, leadSeconds > 0 else { throw RuntimeError.invalidSplice }
        guard phase == .running, !pauseInProgress, producerActive,
              let timeline,
              timeline.source == .generatedDriving,
              legIndex == 0,
              monotonicOriginNanoseconds != nil else {
            throw RuntimeError.invalidSessionState
        }
        let anchorGeneration = generation
        let anchorRevision = timelineRevision
        let now = await clock.nowNanoseconds()
        guard generation == anchorGeneration,
              timelineRevision == anchorRevision,
              phase == .running, !pauseInProgress, producerActive,
              let elapsed = runningElapsedSeconds(now: now) else {
            throw ContractError.staleProposal
        }
        let target = elapsed + leadSeconds
        let leg = timeline.legs[0]
        guard target.isFinite, target < leg.durationSeconds else { throw RuntimeError.invalidSplice }
        let frame = leg.frame(at: target)
        guard frame.distanceMeters > 0,
              let speed = frame.modeledSpeedMPS, speed.isFinite, speed > 0 else {
            throw RuntimeError.invalidSplice
        }
        return DrivingSpliceAnchor(generation: anchorGeneration, revision: anchorRevision, frame: frame)
    }

    public func replaceDrivingRemainder(anchor: DrivingSpliceAnchor, suffix: TimelineLeg) async throws {
        guard phase == .running, !pauseInProgress, producerActive,
              timelineRevision < UInt64.max,
              generation == anchor.generation,
              timelineRevision == anchor.revision,
              let oldTimeline = timeline,
              oldTimeline.source == .generatedDriving,
              legIndex == 0,
              monotonicOriginNanoseconds != nil else {
            throw ContractError.staleProposal
        }

        let oldLeg = oldTimeline.legs[0]
        let combinedLeg = try SessionTimelineSplicer.splice(
            oldLeg: oldLeg,
            anchorFrame: anchor.frame,
            suffix: suffix
        )
        let candidate = try Timeline(source: .generatedDriving, legs: [combinedLeg])

        let now = await clock.nowNanoseconds()
        guard generation == anchor.generation,
              timelineRevision == anchor.revision,
              phase == .running, !pauseInProgress, producerActive,
              let elapsed = runningElapsedSeconds(now: now),
              elapsed < anchor.frame.elapsedSeconds else {
            throw ContractError.staleProposal
        }

        timeline = candidate
        timelineRevision += 1
        if let pendingWrite, pendingWrite.frame.elapsedSeconds >= anchor.frame.elapsedSeconds {
            self.pendingWrite = nil
        }
    }

    private func validateCanBegin() throws {
        if recoveryRequired || phase == .unknown { throw RuntimeError.recoveryRequired }
        guard controlTask == nil else { throw RuntimeError.operationInProgress }
        guard phase != .stopping else { throw RuntimeError.invalidSessionState }
        guard SessionTransition.canBeginSession(from: phase) else { throw RuntimeError.invalidSessionState }
    }

    private func beginSession(timeline sessionTimeline: Timeline?, firstFrame: PlaybackFrame, rate: Double) async throws {
        guard incrementGeneration() else { throw RuntimeError.sequenceOverflow }
        let sessionGeneration = generation
        heartbeatTask?.cancel()
        heartbeatTask = nil
        timeline = sessionTimeline
        timelineRevision = 0
        legIndex = 0
        playbackRate = rate
        elapsedAnchorSeconds = 0
        monotonicOriginNanoseconds = nil
        lastSchedulerWakeNanoseconds = nil
        plannedFrame = firstFrame
        safeFrame = nil
        lastAcknowledgedCoordinate = nil
        lastAcknowledgedSequence = nil
        capabilities = nil
        backendPrepared = false
        possibleServiceEffects = false
        channelQuarantined = false
        isPreviewOnly = false
        stopOutcome = nil
        healthTask?.cancel()
        healthTask = nil
        pendingWrite = nil
        activeWrite = nil
        nextSequence = 0
        writeToken = 0
        phase = .preparing
        message = "Preparing the location session."

        let task = Task { [self] in
            try await performStartup(sessionTimeline: sessionTimeline, firstFrame: firstFrame,
                                     sessionGeneration: sessionGeneration)
        }
        controlTask = task
        defer { if generation == sessionGeneration { controlTask = nil } }
        try await task.value
    }

    private func performStartup(sessionTimeline: Timeline?, firstFrame: PlaybackFrame,
                                sessionGeneration: UInt64) async throws {
        guard generation == sessionGeneration, phase == .preparing,
              !Task.isCancelled else { throw ContractError.cancelled }
        do {
            possibleServiceEffects = true
            let preparedCapabilities = try await boundedOperation(
                clock: clock,
                timeoutNanoseconds: RuntimePolicy.prepareTimeoutNanoseconds
            ) { [backend] in
                try await backend.prepare()
            }
            guard generation == sessionGeneration, phase == .preparing, !Task.isCancelled else { throw ContractError.cancelled }
            guard preparedCapabilities.canSetCoordinate else { throw RuntimeError.backendUnavailable }
            capabilities = preparedCapabilities
            backendPrepared = true
            isPreviewOnly = preparedCapabilities.isPreviewOnly

            let firstSequence = try reserveSequence()
            let receipt = try await boundedOperation(
                clock: clock,
                timeoutNanoseconds: RuntimePolicy.setTimeoutNanoseconds
            ) { [backend] in
                try await backend.setCoordinate(firstFrame.coordinate, sequence: firstSequence)
            }
            guard generation == sessionGeneration, phase == .preparing else { throw ContractError.cancelled }
            try validate(receipt: receipt, expectedSequence: firstSequence)
            recordAccepted(frame: firstFrame, sequence: firstSequence)

            let now = await clock.nowNanoseconds()
            guard generation == sessionGeneration, phase == .preparing else { throw ContractError.cancelled }

            if sessionTimeline == nil {
                phase = .holding
                message = "Coordinate is held by the active service session."
                await startHealthMonitor(generation: sessionGeneration)
                return
            }

            guard let sessionTimeline else { throw ContractError.invalidTimeline }
            let firstLeg = sessionTimeline.legs[0]
            if firstLeg.durationSeconds == 0 {
                completeAcceptedEndpoint(finalFrame: firstFrame)
                await startHealthMonitor(generation: sessionGeneration)
            } else {
                monotonicOriginNanoseconds = now
                lastSchedulerWakeNanoseconds = now
                phase = .running
                message = nil
                startProducer(generation: sessionGeneration, origin: now)
                await startHealthMonitor(generation: sessionGeneration)
            }
        } catch {
            if isTimeoutOrInconsistent(error), generation == sessionGeneration || phase == .stopping {
                channelQuarantined = true
            }
            if generation == sessionGeneration, phase == .preparing {
                await reconcileFailedStartup(generation: sessionGeneration)
            }
            throw error
        }
    }

    private func reconcileFailedStartup(generation startupGeneration: UInt64) async {
        var outcome: StopOutcome = .unknown
        if !channelQuarantined, backendPrepared {
            outcome = (try? await boundedOperation(
                clock: clock,
                timeoutNanoseconds: RuntimePolicy.clearTimeoutNanoseconds
            ) { [backend] in
                try await backend.clear()
            }) ?? .unknown
        }
        guard generation == startupGeneration, phase == .preparing else { return }
        _ = try? await boundedOperation(
            clock: clock,
            timeoutNanoseconds: RuntimePolicy.disconnectTimeoutNanoseconds
        ) { [backend] in
            await backend.disconnect()
        }
        guard generation == startupGeneration, phase == .preparing else { return }
        backendPrepared = false

        switch outcome {
        case .serviceAcknowledged, .previewStopped, .notActive:
            phase = .stopped
            possibleServiceEffects = false
            recoveryRequired = false
            channelQuarantined = false
            message = "The failed session was cleared before activation."
        case .unknown:
            phase = .unknown
            recoveryRequired = true
            message = "The first device write outcome is uncertain."
        }
    }

    private func startProducer(generation producerGeneration: UInt64, origin: UInt64) {
        producerTask?.cancel()
        producerActive = true
        producerTask = Task { [weak self] in
            await self?.producerLoop(generation: producerGeneration, origin: origin)
        }
    }

    private func producerLoop(generation producerGeneration: UInt64, origin: UInt64) async {
        var nextDeadline = SessionTiming.clampedAdd(origin, RuntimePolicy.cadenceNanoseconds)
        while !Task.isCancelled {
            do {
                try await clock.sleep(untilNanoseconds: nextDeadline)
            } catch {
                return
            }
            guard !Task.isCancelled, generation == producerGeneration, phase == .running,
                  producerActive, monotonicOriginNanoseconds == origin else { return }
            let now = await clock.nowNanoseconds()
            guard !Task.isCancelled, generation == producerGeneration, phase == .running,
                  producerActive, monotonicOriginNanoseconds == origin else { return }

            let lastWake = lastSchedulerWakeNanoseconds ?? origin
            if now > lastWake && now - lastWake > RuntimePolicy.schedulerStallNanoseconds {
                applySchedulerStall()
                return
            }
            lastSchedulerWakeNanoseconds = now

            let shouldContinue = publishDueFrame(now: now, generation: producerGeneration)
            guard shouldContinue else { return }
            while nextDeadline <= now {
                nextDeadline = SessionTiming.clampedAdd(nextDeadline, RuntimePolicy.cadenceNanoseconds)
                if nextDeadline == UInt64.max { break }
            }
        }
    }

    private func publishDueFrame(now: UInt64, generation producerGeneration: UInt64) -> Bool {
        guard let timeline,
              legIndex < timeline.legs.count,
              let origin = monotonicOriginNanoseconds else { return false }
        let leg = timeline.legs[legIndex]
        let elapsed = SessionTiming.elapsedSeconds(
            anchorSeconds: elapsedAnchorSeconds,
            originNanoseconds: origin,
            nowNanoseconds: now,
            playbackRate: playbackRate,
            durationSeconds: leg.durationSeconds
        )
        if elapsed >= leg.durationSeconds {
            let endpoint = leg.frame(at: leg.durationSeconds)
            enqueue(frame: endpoint, endpoint: true, generation: producerGeneration)
            producerActive = false
            return false
        }
        enqueue(frame: leg.frame(at: elapsed), endpoint: false, generation: producerGeneration)
        return true
    }

    private func enqueue(frame: PlaybackFrame, endpoint: Bool, generation writeGeneration: UInt64) {
        guard generation == writeGeneration, phase == .running else { return }
        plannedFrame = frame
        pendingWrite = PendingWrite(
            generation: writeGeneration,
            frame: frame,
            endpoint: endpoint,
            heartbeat: false
        )
        startWriterIfNeeded(generation: writeGeneration)
    }

    private func enqueueHeartbeat(frame: PlaybackFrame, generation writeGeneration: UInt64) {
        guard generation == writeGeneration,
              phase == .holding || phase == .awaitingBoundaryConfirmation || phase == .paused,
              recoveryTask == nil,
              !pauseInProgress,
              controlTask == nil,
              !writerRunning,
              pendingWrite == nil,
              activeWrite == nil,
              !channelQuarantined else { return }
        pendingWrite = PendingWrite(
            generation: writeGeneration,
            frame: frame,
            endpoint: false,
            heartbeat: true
        )
        startWriterIfNeeded(generation: writeGeneration)
    }

    private func startWriterIfNeeded(generation writerGeneration: UInt64) {
        guard !writerRunning else { return }
        writerRunning = true
        writerEpoch &+= 1
        let epoch = writerEpoch
        writerTask = Task { [weak self] in
            await self?.writerLoop(generation: writerGeneration, epoch: epoch)
        }
    }

    private func writerLoop(generation writerGeneration: UInt64, epoch: UInt64) async {
        while !Task.isCancelled {
            guard let write = dequeuePendingWrite(generation: writerGeneration) else {
                finishWriter(epoch: epoch)
                return
            }
            do {
                let receipt = try await boundedOperation(
                    clock: clock,
                    timeoutNanoseconds: RuntimePolicy.setTimeoutNanoseconds
                ) { [backend] in
                    try await backend.setCoordinate(write.frame.coordinate, sequence: write.sequence)
                }
                handleWriteSuccess(write, receipt: receipt)
            } catch {
                handleWriteFailure(write, error: error)
                finishWriter(epoch: epoch)
                return
            }

            guard generation == writerGeneration,
                  phase == .running || pauseInProgress || phase == .holding ||
                    phase == .awaitingBoundaryConfirmation || (phase == .paused && write.heartbeat) else {
                finishWriter(epoch: epoch)
                return
            }
        }
        finishWriter(epoch: epoch)
    }

    private func dequeuePendingWrite(generation writerGeneration: UInt64) -> ActiveWrite? {
        guard generation == writerGeneration, phase != .stopping, phase != .unknown else { return nil }
        guard let pending = pendingWrite, pending.generation == writerGeneration else { return nil }
        guard let sequence = reserveSequenceOrNil(), writeToken < UInt64.max else {
            channelQuarantined = true
            markUnknown(message: "The emission sequence reached its safety limit.")
            return nil
        }
        pendingWrite = nil
        writeToken += 1
        let write = ActiveWrite(
            token: writeToken,
            sequence: sequence,
            generation: writerGeneration,
            frame: pending.frame,
            endpoint: pending.endpoint,
            heartbeat: pending.heartbeat
        )
        activeWrite = write
        return write
    }

    private func handleWriteSuccess(_ write: ActiveWrite, receipt: EmissionReceipt) {
        guard activeWrite?.token == write.token, generation == write.generation else { return }
        activeWrite = nil
        do {
            try validate(receipt: receipt, expectedSequence: write.sequence)
        } catch {
            channelQuarantined = true
            markUnknown(message: "The backend returned an inconsistent acknowledgement.")
            return
        }
        recordAccepted(frame: write.frame, sequence: write.sequence)
        if write.endpoint {
            completeAcceptedEndpoint(finalFrame: write.frame)
        }
    }

    private func handleWriteFailure(_ write: ActiveWrite, error: Error) {
        guard activeWrite?.token == write.token else { return }
        activeWrite = nil
        if isTimeoutOrInconsistent(error) {
            // A timed-out write may still reach the service after this process stops waiting.
            // Preserve that fact for cleanup even when stop has already invalidated the generation.
            channelQuarantined = true
        }
        guard generation == write.generation, phase != .stopping else { return }
        if write.heartbeat {
            switch phase {
            case .holding:
                beginRecovery(generation: write.generation, autoResume: true)
            case .paused where recoveryTask == nil:
                beginRecovery(generation: write.generation, autoResume: false)
            default:
                markUnknown(message: "A location write did not reach a trustworthy outcome.")
            }
            return
        }
        if phase == .running || phase == .holding {
            beginRecovery(generation: write.generation, autoResume: !pauseInProgress)
        } else if phase == .paused, recoveryTask != nil {
            return
        } else {
            markUnknown(message: "A location write did not reach a trustworthy outcome.")
        }
    }

    private func finishWriter(epoch: UInt64) {
        guard writerEpoch == epoch else { return }
        writerRunning = false
    }

    private func completeAcceptedEndpoint(finalFrame: PlaybackFrame) {
        guard let timeline else { return }
        plannedFrame = finalFrame
        safeFrame = finalFrame
        elapsedAnchorSeconds = timeline.legs[legIndex].durationSeconds
        monotonicOriginNanoseconds = nil
        lastSchedulerWakeNanoseconds = nil
        producerActive = false
        producerTask?.cancel()
        producerTask = nil
        phase = SessionTransition.endpointPhase(hasAnotherLeg: legIndex + 1 < timeline.legs.count)
        message = phase == .awaitingBoundaryConfirmation
            ? "Track segment finished; explicit confirmation is required."
            : "Destination is held until explicitly cleared."
    }

    private func applySchedulerStall() {
        if activeWrite != nil {
            channelQuarantined = true
            writerTask?.cancel()
        }
        beginRecovery(generation: generation, autoResume: !pauseInProgress)
    }

    private func beginRecovery(generation recoveryGeneration: UInt64, autoResume: Bool) {
        guard generation == recoveryGeneration,
              phase == .running || phase == .holding || phase == .paused else { return }
        if recoveryTask != nil {
            if !autoResume { recoveryAutoResume = false }
            return
        }
        if phase == .running || phase == .holding {
            producerTask?.cancel()
            producerTask = nil
            producerActive = false
            pendingWrite = nil
            let frozen = safeFrame ?? currentFrame(atSafeProgress: true)
            elapsedAnchorSeconds = frozen?.elapsedSeconds ?? 0
            plannedFrame = frozen
            monotonicOriginNanoseconds = nil
            lastSchedulerWakeNanoseconds = nil
            phase = .paused
        }
        recoveryAutoResume = autoResume
        backendPrepared = false
        message = "Reconnecting to iPhone…"
        recoveryTask = Task { [weak self] in
            await self?.recoverBackend(generation: recoveryGeneration)
        }
    }

    private func recoverBackend(generation recoveryGeneration: UInt64) async {
        let startedAt = await clock.nowNanoseconds()
        let deadline = SessionTiming.clampedAdd(startedAt, RuntimePolicy.recoveryBudgetNanoseconds)
        var backoff = RuntimePolicy.recoveryInitialBackoffNanoseconds

        if let writerTask {
            do {
                try await boundedOperation(
                    clock: clock,
                    timeoutNanoseconds: RuntimePolicy.drainTimeoutNanoseconds
                ) {
                    await writerTask.value
                }
            } catch {
                writerTask.cancel()
                channelQuarantined = true
            }
        }

        while !Task.isCancelled,
              generation == recoveryGeneration,
              phase == .paused {
            if await clock.nowNanoseconds() >= deadline { break }
            do {
                if let recoveringBackend = backend as? any TransientRecoveryBackend {
                    try await recoveringBackend.resetForTransientRecovery()
                }
                let preparedCapabilities = try await boundedOperation(
                    clock: clock,
                    timeoutNanoseconds: RuntimePolicy.prepareTimeoutNanoseconds
                ) { [backend] in
                    try await backend.prepare()
                }
                guard generation == recoveryGeneration, phase == .paused,
                      !Task.isCancelled else { return }
                guard preparedCapabilities.canSetCoordinate,
                      await clock.nowNanoseconds() <= deadline else {
                    throw RuntimeError.backendUnavailable
                }
                capabilities = preparedCapabilities
                isPreviewOnly = preparedCapabilities.isPreviewOnly
                backendPrepared = true
                channelQuarantined = false

                if recoveryAutoResume {
                    if timeline == nil {
                        try await reassertHold(
                            generation: recoveryGeneration,
                            requiringRecoveryIntent: true
                        )
                    } else {
                        try await resumeTimedPlayback(
                            generation: recoveryGeneration,
                            requiringRecoveryIntent: true
                        )
                    }
                }
                guard generation == recoveryGeneration, phase != .stopping else { return }
                if phase == .paused { message = "Playback is paused." }
                recoveryTask = nil
                recoveryAutoResume = false
                return
            } catch {
                guard generation == recoveryGeneration, phase == .paused,
                      !Task.isCancelled else { return }
                backendPrepared = false
                let now = await clock.nowNanoseconds()
                guard now < deadline else { break }
                let nextAttempt = min(
                    SessionTiming.clampedAdd(now, backoff),
                    deadline
                )
                do {
                    try await clock.sleep(untilNanoseconds: nextAttempt)
                } catch {
                    return
                }
                backoff = min(backoff * 2, RuntimePolicy.recoveryMaximumBackoffNanoseconds)
            }
        }

        guard generation == recoveryGeneration, phase == .paused,
              !Task.isCancelled else { return }
        recoveryTask = nil
        recoveryAutoResume = false
        markUnknown(message: "Lost the connection to the iPhone.")
    }

    private func resumeTimedPlayback(
        generation resumeGeneration: UInt64,
        requiringRecoveryIntent: Bool
    ) async throws {
        guard timeline != nil else { throw RuntimeError.notRunning }
        let now = await clock.nowNanoseconds()
        guard generation == resumeGeneration, phase == .paused else { throw ContractError.cancelled }
        if requiringRecoveryIntent, !recoveryAutoResume { return }
        monotonicOriginNanoseconds = now
        lastSchedulerWakeNanoseconds = now
        phase = .running
        message = nil
        startProducer(generation: resumeGeneration, origin: now)
    }

    private func reassertHold(
        generation resumeGeneration: UInt64,
        requiringRecoveryIntent: Bool
    ) async throws {
        guard timeline == nil, let frame = safeFrame ?? plannedFrame else {
            throw RuntimeError.notRunning
        }
        let sequence = try reserveSequence()
        let receipt = try await boundedOperation(
            clock: clock,
            timeoutNanoseconds: RuntimePolicy.setTimeoutNanoseconds
        ) { [backend] in
            try await backend.setCoordinate(frame.coordinate, sequence: sequence)
        }
        guard generation == resumeGeneration, phase == .paused else { throw ContractError.cancelled }
        try validate(receipt: receipt, expectedSequence: sequence)
        recordAccepted(frame: frame, sequence: sequence)
        if requiringRecoveryIntent, !recoveryAutoResume { return }
        phase = .holding
        message = "Coordinate is held by the active service session."
    }

    private func runningElapsedSeconds(now: UInt64) -> Double? {
        guard let timeline,
              legIndex < timeline.legs.count,
              let origin = monotonicOriginNanoseconds else { return nil }
        return SessionTiming.elapsedSeconds(
            anchorSeconds: elapsedAnchorSeconds,
            originNanoseconds: origin,
            nowNanoseconds: now,
            playbackRate: playbackRate,
            durationSeconds: timeline.legs[legIndex].durationSeconds
        )
    }

    private func currentFrame(atSafeProgress: Bool) -> PlaybackFrame? {
        guard let timeline, legIndex < timeline.legs.count else { return safeFrame }
        let elapsed = atSafeProgress ? (safeFrame?.elapsedSeconds ?? 0) : elapsedAnchorSeconds
        return timeline.legs[legIndex].frame(at: elapsed)
    }

    private func beginStop() {
        _ = incrementGeneration()
        stoppedDuringRecovery = recoveryTask != nil
        recoveryAutoResume = false
        recoveryTask?.cancel()
        phase = .stopping
        message = "Stopping and clearing the location session."
        pauseInProgress = false
        producerTask?.cancel()
        producerTask = nil
        producerActive = false
        pendingWrite = nil
        writerTask?.cancel()
        controlTask?.cancel()
        healthTask?.cancel()
        healthTask = nil
        heartbeatTask?.cancel()
        heartbeatTask = nil
    }

    private func finishStop() async -> StopOutcome {
        var outcome: StopOutcome?
        var drainUncertain = false

        if let controlTask {
            do {
                try await boundedOperation(clock: clock, timeoutNanoseconds: RuntimePolicy.drainTimeoutNanoseconds) {
                    _ = await controlTask.result
                }
            } catch {
                controlTask.cancel()
                drainUncertain = true
                channelQuarantined = true
            }
        }
        self.controlTask = nil

        if let writerTask {
            do {
                try await boundedOperation(
                    clock: clock,
                    timeoutNanoseconds: RuntimePolicy.drainTimeoutNanoseconds
                ) {
                    await writerTask.value
                }
            } catch {
                writerTask.cancel()
                drainUncertain = true
                channelQuarantined = true
            }
        }
        self.writerTask = nil
        writerRunning = false
        activeWrite = nil

        if let recoveryTask {
            do {
                try await boundedOperation(
                    clock: clock,
                    timeoutNanoseconds: RuntimePolicy.drainTimeoutNanoseconds
                ) {
                    await recoveryTask.value
                }
            } catch {
                recoveryTask.cancel()
                drainUncertain = true
                channelQuarantined = true
            }
        }
        self.recoveryTask = nil

        if drainUncertain || channelQuarantined {
            outcome = .unknown
        } else {
            if (recoveryRequired || stoppedDuringRecovery) && !backendPrepared {
                do {
                    if stoppedDuringRecovery,
                       let recoveringBackend = backend as? any TransientRecoveryBackend {
                        try await recoveringBackend.resetForTransientRecovery()
                    }
                    _ = try await boundedOperation(
                        clock: clock,
                        timeoutNanoseconds: RuntimePolicy.prepareTimeoutNanoseconds
                    ) { [backend] in
                        try await backend.prepare()
                    }
                    backendPrepared = true
                } catch {
                    outcome = .unknown
                }
            }

            if outcome == nil {
                if backendPrepared || possibleServiceEffects {
                    do {
                        outcome = try await boundedOperation(
                            clock: clock,
                            timeoutNanoseconds: RuntimePolicy.clearTimeoutNanoseconds
                        ) { [backend] in
                            try await backend.clear()
                        }
                    } catch {
                        if (error as? ContractError) == .timedOut { channelQuarantined = true }
                        outcome = .unknown
                    }
                } else {
                    outcome = .notActive
                }
            }
        }

        do {
            try await boundedOperation(
                clock: clock,
                timeoutNanoseconds: RuntimePolicy.disconnectTimeoutNanoseconds
            ) { [backend] in
                await backend.disconnect()
            }
            backendPrepared = false
        } catch {
            channelQuarantined = true
            outcome = .unknown
        }

        let finalOutcome = outcome ?? .unknown
        stopOutcome = finalOutcome
        lastStopOutcome = finalOutcome
        switch finalOutcome {
        case .serviceAcknowledged, .previewStopped, .notActive:
            phase = .stopped
            possibleServiceEffects = false
            recoveryRequired = false
            channelQuarantined = false
            message = finalOutcome == .serviceAcknowledged
                ? "The service acknowledged the clear request; physical restoration was not independently observed."
                : "The session is stopped."
        case .unknown:
            phase = .unknown
            recoveryRequired = true
            message = "The final device state is unknown."
        }
        activeStopTask = nil
        stoppedDuringRecovery = false
        return finalOutcome
    }

    private func startHealthMonitor(generation sessionGeneration: UInt64) async {
        startHeartbeat(generation: sessionGeneration)
        healthTask?.cancel()
        guard let reporting = backend as? any BackendHealthReporting else { return }
        let stream = await reporting.healthEvents()
        guard generation == sessionGeneration, phase != .stopping,
              phase != .stopped, phase != .unknown else { return }
        healthTask = Task { [weak self] in
            for await event in stream {
                await self?.handleHealthEvent(event, generation: sessionGeneration)
                return
            }
        }
    }

    private func startHeartbeat(generation sessionGeneration: UInt64) {
        heartbeatTask?.cancel()
        heartbeatTask = Task { [weak self] in
            await self?.heartbeatLoop(generation: sessionGeneration)
        }
    }

    private func heartbeatLoop(generation sessionGeneration: UInt64) async {
        var deadline = SessionTiming.clampedAdd(
            await clock.nowNanoseconds(),
            RuntimePolicy.stationaryReassertNanoseconds
        )
        while !Task.isCancelled, generation == sessionGeneration {
            do {
                try await clock.sleep(untilNanoseconds: deadline)
            } catch {
                return
            }
            guard !Task.isCancelled, generation == sessionGeneration else { return }

            if phase == .holding || phase == .awaitingBoundaryConfirmation || phase == .paused,
               recoveryTask == nil,
               !pauseInProgress,
               controlTask == nil,
               !writerRunning,
               pendingWrite == nil,
               activeWrite == nil,
               !channelQuarantined,
               let frame = safeFrame ?? plannedFrame {
                enqueueHeartbeat(frame: frame, generation: sessionGeneration)
            }

            let nextDeadline = SessionTiming.clampedAdd(
                deadline,
                RuntimePolicy.stationaryReassertNanoseconds
            )
            guard nextDeadline > deadline else { return }
            var advancedDeadline = nextDeadline
            let now = await clock.nowNanoseconds()
            if advancedDeadline <= now {
                let interval = RuntimePolicy.stationaryReassertNanoseconds
                let missedIntervals = (now - advancedDeadline) / interval + 1
                let (missedNanoseconds, multiplyOverflow) = missedIntervals.multipliedReportingOverflow(by: interval)
                guard !multiplyOverflow else { return }
                let (next, addOverflow) = advancedDeadline.addingReportingOverflow(missedNanoseconds)
                guard !addOverflow, next > advancedDeadline else { return }
                advancedDeadline = next
            }
            deadline = advancedDeadline
        }
    }

    private func handleHealthEvent(_ event: BackendHealthEvent, generation sessionGeneration: UInt64) {
        guard generation == sessionGeneration else { return }
        switch phase {
        case .preparing, .holding, .running, .paused, .awaitingBoundaryConfirmation, .reconnecting:
            channelQuarantined = true
            markUnknown(message: event == .connectionLost
                ? "The backend connection was lost."
                : "The backend reported uncertain state.")
        case .idle, .stopping, .stopped, .unknown:
            return
        }
    }

    private func recordAccepted(frame: PlaybackFrame, sequence: UInt64) {
        safeFrame = frame
        if !isPreviewOnly {
            lastAcknowledgedCoordinate = frame.coordinate
            lastAcknowledgedSequence = sequence
        }
    }

    private func validate(receipt: EmissionReceipt, expectedSequence: UInt64) throws {
        guard receipt.sequence == expectedSequence else { throw RuntimeError.acknowledgementMismatch }
        if isPreviewOnly {
            guard !receipt.serviceAcknowledged else { throw RuntimeError.acknowledgementMismatch }
        } else {
            guard receipt.serviceAcknowledged else { throw RuntimeError.acknowledgementMismatch }
        }
    }

    private func reserveSequence() throws -> UInt64 {
        guard let sequence = reserveSequenceOrNil() else { throw RuntimeError.sequenceOverflow }
        return sequence
    }

    private func reserveSequenceOrNil() -> UInt64? {
        guard nextSequence < UInt64.max else { return nil }
        let sequence = nextSequence
        nextSequence += 1
        return sequence
    }

    private func incrementGeneration() -> Bool {
        guard generation < UInt64.max else { return false }
        generation += 1
        return true
    }

    private func isTimeoutOrInconsistent(_ error: Error) -> Bool {
        if let contractError = error as? ContractError {
            return contractError == .timedOut
        }
        return error is RuntimeError
    }

    private func markUnknown(message staticMessage: String) {
        recoveryTask?.cancel()
        recoveryTask = nil
        recoveryAutoResume = false
        heartbeatTask?.cancel()
        heartbeatTask = nil
        producerTask?.cancel()
        producerTask = nil
        producerActive = false
        pendingWrite = nil
        monotonicOriginNanoseconds = nil
        lastSchedulerWakeNanoseconds = nil
        phase = .unknown
        recoveryRequired = true
        message = staticMessage
    }
}
