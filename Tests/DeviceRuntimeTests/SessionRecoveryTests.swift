import XCTest
import LocationContracts
import DeviceRuntime

actor RecoveryBackend: LocationBackend {
    private let clock: ManualClock
    private var failingSequences: Set<UInt64>
    private var delayedSequences: Set<UInt64>
    private var prepareFailuresRemaining: Int
    private let failEveryPrepare: Bool
    private var prepareCalls = 0
    private var hasPrepared = false
    private var setCalls: [UInt64] = []
    private var setCoordinates: [Coordinate] = []
    private var clearCalls = 0
    private var disconnectCalls = 0

    init(
        clock: ManualClock,
        failingSequences: Set<UInt64> = [],
        delayedSequences: Set<UInt64> = [],
        prepareFailures: Int = 0,
        failEveryPrepare: Bool = false
    ) {
        self.clock = clock
        self.failingSequences = failingSequences
        self.delayedSequences = delayedSequences
        self.prepareFailuresRemaining = prepareFailures
        self.failEveryPrepare = failEveryPrepare
    }

    func prepare() async throws -> BackendCapabilities {
        prepareCalls += 1
        if hasPrepared, failEveryPrepare || prepareFailuresRemaining > 0 {
            if prepareFailuresRemaining > 0 { prepareFailuresRemaining -= 1 }
            throw RuntimeError.backendUnavailable
        }
        hasPrepared = true
        return BackendCapabilities(canSetCoordinate: true, isPreviewOnly: false)
    }

    func setCoordinate(_ coordinate: Coordinate, sequence: UInt64) async throws -> EmissionReceipt {
        setCalls.append(sequence)
        setCoordinates.append(coordinate)
        if delayedSequences.remove(sequence) != nil {
            let deadline = SessionTiming.clampedAdd(await clock.nowNanoseconds(), 30_000_000_000)
            try await clock.sleep(untilNanoseconds: deadline)
        }
        if failingSequences.remove(sequence) != nil {
            throw RuntimeError.backendUnavailable
        }
        return EmissionReceipt(sequence: sequence, serviceAcknowledged: true)
    }

    func clear() async throws -> StopOutcome {
        clearCalls += 1
        return .serviceAcknowledged
    }

    func disconnect() async {
        disconnectCalls += 1
    }

    func prepareCallCount() -> Int { prepareCalls }
    func setSequences() -> [UInt64] { setCalls }
    func coordinates() -> [Coordinate] { setCoordinates }
    func clearCallCount() -> Int { clearCalls }
    func disconnectCallCount() -> Int { disconnectCalls }
}

final class SessionRecoveryTests: XCTestCase, @unchecked Sendable {
    func testWriteFailuresRetryPreparationFreezeElapsedAndCompleteRoute() async throws {
        let clock = ManualClock()
        let backend = RecoveryBackend(
            clock: clock,
            failingSequences: [1, 2],
            prepareFailures: 2
        )
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTimeline(duration: 2, distanceMeters: 20), playbackRate: 1)

        try await clock.advance(by: 500_000_000)
        let firstRecovery = await pumpUntil {
            let snapshot = await runner.snapshot()
            return snapshot.phase == .paused && snapshot.message == "Reconnecting to iPhone…"
        }
        XCTAssertTrue(firstRecovery)
        let frozen = await runner.snapshot()
        XCTAssertEqual(frozen.legElapsedSeconds, 0, accuracy: 0.000_001)
        let firstPrepareAttempt = await pumpUntil { await backend.prepareCallCount() == 2 }
        XCTAssertTrue(firstPrepareAttempt)
        let firstRetryScheduled = await waitForDeadline(clock, 1_500_000_000)
        XCTAssertTrue(firstRetryScheduled)

        try await clock.advance(by: 1_000_000_000)
        let secondPrepareAttempt = await pumpUntil { await backend.prepareCallCount() == 3 }
        XCTAssertTrue(secondPrepareAttempt)
        let stillFrozen = await runner.snapshot()
        XCTAssertEqual(stillFrozen.phase, .paused)
        XCTAssertEqual(stillFrozen.legElapsedSeconds, 0, accuracy: 0.000_001)

        let secondRetryScheduled = await waitForDeadline(clock, 3_500_000_000)
        XCTAssertTrue(secondRetryScheduled)
        try await clock.advance(by: 2_000_000_000)
        let firstResume = await pumpUntil { await snapshotIsPhase(runner, .running) }
        XCTAssertTrue(firstResume)
        let resumed = await runner.snapshot()
        XCTAssertEqual(resumed.legElapsedSeconds, 0, accuracy: 0.000_001)

        try await clock.advance(by: 500_000_000)
        let secondWriteFailed = await pumpUntil { await backend.setSequences().contains(2) }
        XCTAssertTrue(secondWriteFailed)
        let secondResume = await pumpUntil { await snapshotIsPhase(runner, .running) }
        XCTAssertTrue(secondResume)

        var completed = false
        for _ in 0..<10 where !completed {
            completed = await snapshotIsPhase(runner, .holding)
            if !completed {
                try await clock.advance(by: 500_000_000)
                await Task.yield()
            }
        }
        let routeCompleted = await pumpUntil { await snapshotIsPhase(runner, .holding) }
        XCTAssertTrue(routeCompleted)
        let sequences = await backend.setSequences()
        XCTAssertTrue(sequences.contains(1))
        XCTAssertTrue(sequences.contains(2))
        let final = await runner.snapshot()
        XCTAssertEqual(final.legElapsedSeconds, 2, accuracy: 0.000_001)
    }

    func testPauseDuringRecoveryPreventsAutomaticResumeAndResumeRestartsRoute() async throws {
        let clock = ManualClock()
        let backend = RecoveryBackend(clock: clock, failingSequences: [1], prepareFailures: 1)
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTimeline(duration: 10, distanceMeters: 100), playbackRate: 1)

        try await clock.advance(by: 500_000_000)
        let enteredRecovery = await pumpUntil { await snapshotIsPhase(runner, .paused) }
        XCTAssertTrue(enteredRecovery)
        await runner.pause()
        let firstPrepareAttempt = await pumpUntil { await backend.prepareCallCount() == 2 }
        XCTAssertTrue(firstPrepareAttempt)
        let retryScheduled = await waitForDeadline(clock, 1_500_000_000)
        XCTAssertTrue(retryScheduled)
        try await clock.advance(by: 1_000_000_000)
        let pausedAfterPrepare = await pumpUntil {
            let snapshot = await runner.snapshot()
            return snapshot.phase == .paused && snapshot.message == "Playback is paused."
        }
        XCTAssertTrue(pausedAfterPrepare)
        try await clock.advance(by: 2_000_000_000)
        let stayedPaused = await runner.snapshot()
        XCTAssertEqual(stayedPaused.phase, .paused)

        try await runner.resume()
        let resumed = await runner.snapshot()
        XCTAssertEqual(resumed.phase, .running)
    }

    func testStopDuringRecoveryCancelsRetryTask() async throws {
        let clock = ManualClock()
        let backend = RecoveryBackend(clock: clock, failingSequences: [1], failEveryPrepare: true)
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTimeline(duration: 10, distanceMeters: 100), playbackRate: 1)

        try await clock.advance(by: 500_000_000)
        let enteredRecovery = await pumpUntil { await snapshotIsPhase(runner, .paused) }
        XCTAssertTrue(enteredRecovery)
        let initialPrepare = await pumpUntil { await backend.prepareCallCount() == 2 }
        XCTAssertTrue(initialPrepare)
        let outcome = await runner.stopAndClear()
        XCTAssertEqual(outcome, .unknown)
        let attemptsAfterStop = await backend.prepareCallCount()
        try await clock.advance(by: 60_000_000_000)
        for _ in 0..<20 { await Task.yield() }
        let attemptsAfterAdvance = await backend.prepareCallCount()
        let disconnectCount = await backend.disconnectCallCount()
        XCTAssertEqual(attemptsAfterAdvance, attemptsAfterStop)
        XCTAssertEqual(disconnectCount, 1)
    }

    func testRecoveryBudgetExhaustionMarksSessionUnknown() async throws {
        let clock = ManualClock()
        let backend = RecoveryBackend(clock: clock, failingSequences: [1], failEveryPrepare: true)
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTimeline(duration: 10, distanceMeters: 100), playbackRate: 1)

        try await clock.advance(by: 500_000_000)
        let enteredRecovery = await pumpUntil { await snapshotIsPhase(runner, .paused) }
        XCTAssertTrue(enteredRecovery)
        let firstPrepareAttempt = await pumpUntil { await backend.prepareCallCount() == 2 }
        XCTAssertTrue(firstPrepareAttempt)
        let retryScheduled = await waitForDeadline(clock, 1_500_000_000)
        XCTAssertTrue(retryScheduled)
        try await clock.advance(by: 600_000_000_000)
        let gaveUp = await pumpUntil {
            let snapshot = await runner.snapshot()
            return snapshot.phase == .unknown && snapshot.message == "Lost the connection to the iPhone."
        }
        XCTAssertTrue(gaveUp)
    }

    func testTimedOutWriteIsCancelledAndRecovers() async throws {
        let clock = ManualClock()
        let backend = RecoveryBackend(clock: clock, delayedSequences: [1])
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTimeline(duration: 10, distanceMeters: 100), playbackRate: 1)

        try await clock.advance(by: 500_000_000)
        let writeStarted = await pumpUntil { await backend.setSequences().contains(1) }
        XCTAssertTrue(writeStarted)
        let timeoutScheduled = await waitForDeadline(clock, 3_500_000_000)
        XCTAssertTrue(timeoutScheduled)
        try await clock.advance(by: 3_000_000_000)
        let recoveryPrepared = await pumpUntil { await backend.prepareCallCount() == 2 }
        XCTAssertTrue(recoveryPrepared)
        let recovered = await pumpUntil { await snapshotIsPhase(runner, .running) }
        XCTAssertTrue(recovered)
        let prepareCount = await backend.prepareCallCount()
        let final = await runner.snapshot()
        XCTAssertEqual(prepareCount, 2)
        XCTAssertEqual(final.phase, .running)
    }

    private func waitForDeadline(_ clock: ManualClock, _ deadline: UInt64) async -> Bool {
        await pumpUntil { await clock.registeredDeadlines().contains(deadline) }
    }
}
