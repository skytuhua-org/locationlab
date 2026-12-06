import XCTest
import LocationContracts
import DeviceRuntime

final class SessionFailureTests: XCTestCase, @unchecked Sendable {
    func testPauseExcludesPausedWallDuration() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTimeline(duration: 10, distanceMeters: 100), playbackRate: 1)

        for expectedCount in 2...3 {
            try await clock.advance(by: 500_000_000)
            let started = await pumpUntil { await backend.setCallCount() >= expectedCount }
            XCTAssertTrue(started)
        }
        await runner.pause()
        let paused = await runner.snapshot()
        XCTAssertEqual(paused.phase, .paused)
        XCTAssertEqual(paused.legElapsedSeconds, 1, accuracy: 0.000_001)

        try await clock.advance(by: 120_000_000_000)
        try await runner.resume()
        try await clock.advance(by: 500_000_000)
        let resumedWrite = await pumpUntil { await backend.setCallCount() >= 4 }
        XCTAssertTrue(resumedWrite)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .running)
        XCTAssertEqual(snapshot.legElapsedSeconds, 1.5, accuracy: 0.000_001)
    }

    func testResumeUsesFrozenElapsed() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTimeline(duration: 10, distanceMeters: 100), playbackRate: 1)

        try await clock.advance(by: 500_000_000)
        _ = await pumpUntil { await backend.setCallCount() >= 2 }
        await runner.pause()
        let paused = await runner.snapshot()
        XCTAssertEqual(paused.legElapsedSeconds, 0.5, accuracy: 0.000_001)

        try await clock.advance(by: 30_000_000_000)
        try await runner.resume()
        try await clock.advance(by: 500_000_000)
        _ = await pumpUntil { await backend.setCallCount() >= 3 }
        let resumed = await runner.snapshot()
        XCTAssertEqual(resumed.legElapsedSeconds, 1.0, accuracy: 0.000_001)
    }

    func testPauseSettlesInFlightFrame() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        await backend.configure(set: .manual)
        let runner = SessionRunner(clock: clock, backend: backend)
        let timeline = try runtimeTimeline(duration: 10, distanceMeters: 100)

        let start = Task { try await runner.start(timeline, playbackRate: 1) }
        _ = await pumpUntil { await backend.pendingSetCount() == 1 }
        _ = await backend.completeNextSet()
        try await start.value

        try await clock.advance(by: 500_000_000)
        let inFlight = await pumpUntil { await backend.pendingSetCount() == 1 }
        XCTAssertTrue(inFlight)
        let pause = Task { await runner.pause() }
        await Task.yield()
        _ = await backend.completeNextSet()
        await pause.value

        let paused = await runner.snapshot()
        XCTAssertEqual(paused.phase, .paused)
        XCTAssertEqual(paused.legElapsedSeconds, 0.5, accuracy: 0.000_001)
        try await runner.resume()
        try await clock.advance(by: 500_000_000)
        let nextPending = await pumpUntil { await backend.pendingSetCount() == 1 }
        XCTAssertTrue(nextPending)
        _ = await backend.completeNextSet()
        let running = await runner.snapshot()
        XCTAssertEqual(running.legElapsedSeconds, 1.0, accuracy: 0.000_001)
    }

    func testRecordedBoundaryRequiresExplicitConfirm() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTwoLegTimeline(firstDuration: 1, secondDuration: 1), playbackRate: 1)
        let heartbeatScheduled = await pumpUntil {
            await clock.registeredDeadlines().contains(3_000_000_000)
        }
        XCTAssertTrue(heartbeatScheduled)

        try await advanceAndSettle(clock: clock, nanoseconds: 1_000_000_000)
        let boundary = await pumpUntil { await snapshotIsPhase(runner, .awaitingBoundaryConfirmation) }
        XCTAssertTrue(boundary)
        let countAtBoundary = await backend.setCallCount()

        try await advanceAndSettle(clock: clock, nanoseconds: 60_000_000_000)
        let countAfterGap = await backend.setCallCount()
        XCTAssertEqual(countAfterGap, countAtBoundary + 1)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .awaitingBoundaryConfirmation)
        XCTAssertEqual(snapshot.legIndex, 0)
    }

    func testNoCrossSegmentWriteBeforeConfirm() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTwoLegTimeline(firstDuration: 1, secondDuration: 1), playbackRate: 1)
        let heartbeatScheduled = await pumpUntil {
            await clock.registeredDeadlines().contains(3_000_000_000)
        }
        XCTAssertTrue(heartbeatScheduled)
        try await advanceAndSettle(clock: clock, nanoseconds: 1_000_000_000)
        _ = await pumpUntil { await snapshotIsPhase(runner, .awaitingBoundaryConfirmation) }
        let calls = await backend.setCallCount()
        try await advanceAndSettle(clock: clock, nanoseconds: 5_000_000_000)
        await assertBackendSetCount(backend, calls + 1)
    }

    func testGapConfirmationStartsNextLegAtZero() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTwoLegTimeline(firstDuration: 1, secondDuration: 1), playbackRate: 1)
        try await advanceAndSettle(clock: clock, nanoseconds: 1_000_000_000)
        _ = await pumpUntil { await snapshotIsPhase(runner, .awaitingBoundaryConfirmation) }

        try await runner.confirmNextLeg()
        let confirmed = await runner.snapshot()
        XCTAssertEqual(confirmed.phase, .running)
        XCTAssertEqual(confirmed.legIndex, 1)
        XCTAssertEqual(confirmed.legElapsedSeconds, 0, accuracy: 0.000_001)
        XCTAssertEqual(confirmed.planned?.coordinate, try runtimeCoordinate())

        try await advanceAndSettle(clock: clock, nanoseconds: 500_000_000)
        let advanced = await runner.snapshot()
        XCTAssertEqual(advanced.legElapsedSeconds, 0.5, accuracy: 0.000_001)
    }

    func testLongSchedulerStallDoesNotJump() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTimeline(duration: 20, distanceMeters: 200), playbackRate: 1)

        let producerScheduled = await pumpUntil {
            await clock.registeredDeadlines().contains(500_000_000)
        }
        XCTAssertTrue(producerScheduled)
        try await clock.advance(by: 5_000_000_001)
        _ = await runner.snapshot()
        let recoveryPrepared = await pumpUntil { await backend.prepareCallCount() == 2 }
        XCTAssertTrue(recoveryPrepared)
        let resumed = await pumpUntil { await snapshotIsPhase(runner, .running) }
        XCTAssertTrue(resumed)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.legElapsedSeconds, 0, accuracy: 0.000_001)
        let setCount = await backend.setCallCount()
        XCTAssertEqual(setCount, 1, "a suspended scheduler must not emit a far-future position")
    }

    func testTransportTimeoutRecoversWithoutClaimingUnacknowledgedSet() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        await backend.configure(set: .manual)
        let runner = SessionRunner(clock: clock, backend: backend)
        let start = Task { try await runner.start(runtimeTimeline(duration: 20, distanceMeters: 200), playbackRate: 1) }
        _ = await pumpUntil { await backend.pendingSetCount() == 1 }
        _ = await backend.completeNextSet()
        try await start.value

        try await clock.advance(by: 500_000_000)
        _ = await pumpUntil { await backend.pendingSetCount() == 1 }
        let timeoutScheduled = await pumpUntil {
            await clock.registeredDeadlines().contains(3_500_000_000)
        }
        XCTAssertTrue(timeoutScheduled)
        try await clock.advance(by: 3_000_000_000)
        let recoveryPrepared = await pumpUntil { await backend.prepareCallCount() == 2 }
        XCTAssertTrue(recoveryPrepared)
        let recovered = await pumpUntil { await snapshotIsPhase(runner, .running) }
        XCTAssertTrue(recovered)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .running)
        XCTAssertNotEqual(snapshot.lastAcknowledgedCoordinate, try runtimeCoordinate(meters: 5))
    }

    func testThreeSecondWriteTimeoutRecoversAndThenClearsChannel() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        await backend.configure(set: .manual)
        let runner = SessionRunner(clock: clock, backend: backend)
        let start = Task { try await runner.start(runtimeTimeline(duration: 20, distanceMeters: 200), playbackRate: 1) }
        _ = await pumpUntil { await backend.pendingSetCount() == 1 }
        _ = await backend.completeNextSet()
        try await start.value
        try await clock.advance(by: 500_000_000)
        _ = await pumpUntil { await backend.pendingSetCount() == 1 }
        let timeoutScheduled = await pumpUntil {
            await clock.registeredDeadlines().contains(3_500_000_000)
        }
        XCTAssertTrue(timeoutScheduled)
        try await clock.advance(by: 3_000_000_000)
        let recoveryPrepared = await pumpUntil { await backend.prepareCallCount() == 2 }
        XCTAssertTrue(recoveryPrepared)
        let recovered = await pumpUntil { await snapshotIsPhase(runner, .running) }
        XCTAssertTrue(recovered)

        let outcome = await runner.stopAndClear()
        XCTAssertEqual(outcome, .serviceAcknowledged)
        await assertBackendClearCount(backend, 1)
        await assertBackendDisconnectCount(backend, 1)
    }

    func testStopInvalidatesPending() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        await backend.configure(set: .manual)
        let runner = SessionRunner(clock: clock, backend: backend)
        let start = Task { try await runner.start(runtimeTimeline(duration: 10, distanceMeters: 100), playbackRate: 1) }
        _ = await pumpUntil { await backend.pendingSetCount() == 1 }
        _ = await backend.completeNextSet()
        try await start.value
        try await clock.advance(by: 500_000_000)
        _ = await pumpUntil { await backend.pendingSetCount() == 1 }

        let outcome = await runner.stopAndClear()
        XCTAssertEqual(outcome, .serviceAcknowledged)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .stopped)
        await assertBackendSetCount(backend, 2)
    }

    func testClearBeforeDisconnect() async throws {
        let backend = RecordingBackend()
        let runner = SessionRunner(clock: ManualClock(), backend: backend)
        try await runner.hold(runtimeCoordinate())
        let outcome = await runner.stopAndClear()
        XCTAssertEqual(outcome, .serviceAcknowledged)
        let calls = await backend.calls()
        XCTAssertEqual(calls.map { call in
            switch call {
            case .prepare: return "prepare"
            case .set: return "set"
            case .clear: return "clear"
            case .disconnect: return "disconnect"
            }
        }, ["prepare", "set", "clear", "disconnect"])
    }

    func testFailedClearUnknown() async throws {
        let backend = RecordingBackend()
        await backend.configure(clear: .fail(.clearFailed))
        let runner = SessionRunner(clock: ManualClock(), backend: backend)
        try await runner.hold(runtimeCoordinate())
        let outcome = await runner.stopAndClear()
        XCTAssertEqual(outcome, .unknown)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .unknown)
        await assertBackendDisconnectCount(backend, 1)
    }

    func testLateWriteCannotReviveStoppedSession() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        await backend.configure(set: .manualIgnoringCancellation)
        let runner = SessionRunner(clock: clock, backend: backend)
        let start = Task { try await runner.start(runtimeTimeline(duration: 10, distanceMeters: 100), playbackRate: 1) }
        _ = await pumpUntil { await backend.pendingSetCount() == 1 }
        _ = await backend.completeNextSet()
        try await start.value
        try await clock.advance(by: 500_000_000)
        _ = await pumpUntil { await backend.pendingSetCount() == 1 }

        let stop = Task { await runner.stopAndClear() }
        await Task.yield()
        try await clock.advance(by: 3_000_000_000)
        let outcome = await stop.value
        XCTAssertEqual(outcome, .unknown)
        _ = await backend.completeNextSet()
        for _ in 0..<20 { await Task.yield() }
        let snapshot = await runner.snapshot()
        XCTAssertNotEqual(snapshot.phase, .running)
        XCTAssertNotEqual(snapshot.phase, .holding)
        await assertBackendSetCount(backend, 2)
    }

    func testStopWhilePreparing() async throws {
        let backend = RecordingBackend()
        await backend.configure(prepare: .manual)
        let runner = SessionRunner(clock: ManualClock(), backend: backend)
        let start = Task { try await runner.start(runtimeTimeline(duration: 2, distanceMeters: 20), playbackRate: 1) }
        _ = await pumpUntil { await backend.pendingPrepareCount() == 1 }

        let stop = Task { await runner.stopAndClear() }
        let outcome = await stop.value
        XCTAssertEqual(outcome, .serviceAcknowledged)
        _ = await backend.completeNextPrepare()
        await expectAsyncThrows { try await start.value }
        await assertBackendSetCount(backend, 0)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .stopped)
    }

    func testStopWhileFirstWriteIgnoresCancellationCannotClearEarly() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        await backend.configure(set: .manualIgnoringCancellation)
        let runner = SessionRunner(clock: clock, backend: backend)
        let start = Task { try await runner.hold(runtimeCoordinate()) }
        let pending = await pumpUntil { await backend.pendingSetCount() == 1 }
        XCTAssertTrue(pending)
        let stop = Task { await runner.stopAndClear() }
        _ = await pumpUntil { await snapshotIsPhase(runner, .stopping) }
        await assertBackendClearCount(backend, 0)
        try await clock.advance(by: 3_000_000_001)
        let outcome = await stop.value
        XCTAssertEqual(outcome, .unknown)
        await assertBackendClearCount(backend, 0)
        _ = await backend.completeNextSet()
        await expectAsyncThrows { try await start.value }
        let final = await runner.snapshot()
        XCTAssertEqual(final.phase, .unknown)
    }

    func testDuplicateBoundaryConfirmationCannotOverlap() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTwoLegTimeline(firstDuration: 1, secondDuration: 1), playbackRate: 1)
        try await advanceAndSettle(clock: clock, nanoseconds: 1_000_000_000)
        let boundary = await pumpUntil { await snapshotIsPhase(runner, .awaitingBoundaryConfirmation) }
        XCTAssertTrue(boundary)
        await backend.configure(set: .manual)
        let first = Task { try await runner.confirmNextLeg() }
        let pending = await pumpUntil { await backend.pendingSetCount() == 1 }
        XCTAssertTrue(pending)
        await expectAsyncThrows { try await runner.confirmNextLeg() }
        _ = await backend.completeNextSet()
        try await first.value
        let maximum = await backend.maximumInFlightWrites()
        XCTAssertEqual(maximum, 1)
    }

    func testFailedClearCanBeRetriedWithoutSettingCoordinate() async throws {
        let backend = RecordingBackend()
        let runner = SessionRunner(clock: ManualClock(), backend: backend)
        try await runner.hold(runtimeCoordinate())
        await backend.configure(clear: .fail(.clearFailed))
        let first = await runner.stopAndClear()
        XCTAssertEqual(first, .unknown)
        await backend.configure(clear: .outcome(.serviceAcknowledged))
        let second = await runner.stopAndClear()
        XCTAssertEqual(second, .serviceAcknowledged)
        await assertBackendSetCount(backend, 1)
        await assertBackendPrepareCount(backend, 2)
    }

    func testStopIsIdempotent() async throws {
        let backend = RecordingBackend()
        let runner = SessionRunner(clock: ManualClock(), backend: backend)
        try await runner.hold(runtimeCoordinate())
        let first = await runner.stopAndClear()
        let second = await runner.stopAndClear()
        XCTAssertEqual(first, second)
        await assertBackendClearCount(backend, 1)
    }

    func testNoNewSessionDuringStop() async throws {
        let backend = RecordingBackend()
        await backend.configure(clear: .manual)
        let runner = SessionRunner(clock: ManualClock(), backend: backend)
        try await runner.hold(runtimeCoordinate())
        let stop = Task { await runner.stopAndClear() }
        _ = await pumpUntil { await backend.pendingClearCount() == 1 }
        await expectAsyncThrows { try await runner.hold(runtimeCoordinate()) }
        _ = await backend.completeNextClear()
        let outcome = await stop.value
        XCTAssertEqual(outcome, .serviceAcknowledged)
        await assertBackendClearCount(backend, 1)
    }

    func testConcurrentStopClearsOnce() async throws {
        let backend = RecordingBackend()
        await backend.configure(clear: .manual)
        let runner = SessionRunner(clock: ManualClock(), backend: backend)
        try await runner.hold(runtimeCoordinate())
        let first = Task { await runner.stopAndClear() }
        let second = Task { await runner.stopAndClear() }
        _ = await pumpUntil { await backend.pendingClearCount() == 1 }
        _ = await backend.completeNextClear()
        let firstOutcome = await first.value
        let secondOutcome = await second.value
        XCTAssertEqual(firstOutcome, secondOutcome)
        await assertBackendClearCount(backend, 1)
    }

    func testUnknownRequiresRecovery() async throws {
        let backend = RecordingBackend()
        await backend.configure(clear: .fail(.clearFailed))
        let runner = SessionRunner(clock: ManualClock(), backend: backend)
        try await runner.hold(runtimeCoordinate())
        _ = await runner.stopAndClear()
        await expectAsyncThrows { try await runner.hold(runtimeCoordinate()) }
        await expectAsyncThrows { try await runner.start(runtimeTimeline(duration: 1, distanceMeters: 1), playbackRate: 1) }
    }

    func testStopWinsOverPendingPause() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        await backend.configure(set: .manual)
        let runner = SessionRunner(clock: clock, backend: backend)
        let start = Task { try await runner.start(runtimeTimeline(duration: 10, distanceMeters: 100), playbackRate: 1) }
        _ = await pumpUntil { await backend.pendingSetCount() == 1 }
        _ = await backend.completeNextSet()
        try await start.value
        try await clock.advance(by: 500_000_000)
        _ = await pumpUntil { await backend.pendingSetCount() == 1 }

        let pause = Task { await runner.pause() }
        await Task.yield()
        let outcome = await runner.stopAndClear()
        await pause.value
        XCTAssertEqual(outcome, .serviceAcknowledged)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .stopped)
        await assertBackendSetCount(backend, 2)
    }

    func testSnapshotProcessesSuspensionBeforeClaimingRunning() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTimeline(duration: 20, distanceMeters: 200), playbackRate: 1)
        try await clock.advance(by: 6_000_000_000)
        let snapshot = await runner.snapshot()
        XCTAssertNotEqual(snapshot.phase, .running)
        XCTAssertNotEqual(snapshot.legElapsedSeconds, 6)
    }

    func testStartupRecoveryDoesNotSetCoordinate() async throws {
        let backend = RecordingBackend()
        let runner = SessionRunner(clock: ManualClock(), backend: backend, recoveryRequired: true)
        await expectAsyncThrows { try await runner.start(runtimeTimeline(duration: 1, distanceMeters: 1), playbackRate: 1) }
        let outcome = await runner.stopAndClear()
        XCTAssertEqual(outcome, .serviceAcknowledged)
        await assertBackendPrepareCount(backend, 1)
        await assertBackendSetCount(backend, 0)
        await assertBackendClearCount(backend, 1)
        await assertBackendDisconnectCount(backend, 1)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .stopped)
    }

    func testFailedStartupRecoveryRemainsUnknown() async throws {
        let backend = RecordingBackend()
        await backend.configure(clear: .fail(.clearFailed))
        let runner = SessionRunner(clock: ManualClock(), backend: backend, recoveryRequired: true)
        let outcome = await runner.stopAndClear()
        XCTAssertEqual(outcome, .unknown)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .unknown)
        await expectAsyncThrows { try await runner.hold(runtimeCoordinate()) }
    }

    func testHealthLossWhileHoldingBecomesUnknown() async throws {
        let backend = RecordingBackend()
        let runner = SessionRunner(clock: ManualClock(), backend: backend)
        try await runner.hold(runtimeCoordinate())
        await backend.emitHealthEvent(.connectionLost)
        let unknown = await pumpUntil { await snapshotIsPhase(runner, .unknown) }
        XCTAssertTrue(unknown)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .unknown)
    }

    func testSchedulerGapExactlyFiveSecondsStillEvaluates() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTimeline(duration: 20, distanceMeters: 200), playbackRate: 1)
        try await clock.advance(by: 5_000_000_000)
        let writeStarted = await pumpUntil { await backend.setCallCount() >= 2 }
        XCTAssertTrue(writeStarted)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .running)
        XCTAssertEqual(snapshot.legElapsedSeconds, 5, accuracy: 0.000_001)
    }
}
