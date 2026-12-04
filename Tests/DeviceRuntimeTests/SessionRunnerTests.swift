import XCTest
import LocationContracts
import DeviceRuntime

final class SessionRunnerTests: XCTestCase, @unchecked Sendable {
    func testHoldPreparesThenSets() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        let coordinate = try runtimeCoordinate()

        try await runner.hold(coordinate)
        let calls = await backend.calls()
        XCTAssertEqual(calls.prefix(2), [.prepare, .set(sequence: 0, coordinate: coordinate)])
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .holding)
        XCTAssertEqual(snapshot.lastAcknowledgedCoordinate, coordinate)
        XCTAssertEqual(snapshot.lastAcknowledgedSequence, 0)
        XCTAssertFalse(snapshot.isPreviewOnly)

        try await advanceAndSettle(clock: clock, nanoseconds: 1_000_000_000)
        let setCount = await backend.setCallCount()
        XCTAssertEqual(setCount, 1, "starter hold semantics send once and keep the prepared session")
    }

    func testFirstWriteFailureDoesNotReportActive() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        await backend.configure(set: .fail(.setFailed))
        let runner = SessionRunner(clock: clock, backend: backend)

        await expectAsyncThrows { try await runner.start(runtimeTimeline(duration: 2, distanceMeters: 20), playbackRate: 1) }
        let snapshot = await runner.snapshot()
        XCTAssertNotEqual(snapshot.phase, .running)
        XCTAssertNotEqual(snapshot.phase, .holding)
        XCTAssertNil(snapshot.lastAcknowledgedCoordinate)
        XCTAssertNotNil(snapshot.message)
    }

    func testStartRejectsInvalidRates() async throws {
        let backend = RecordingBackend()
        let runner = SessionRunner(clock: ManualClock(), backend: backend)
        let timeline = try runtimeTimeline(duration: 2, distanceMeters: 20)
        for rate in [0.0, 0.24, 4.01, Double.nan, Double.infinity] {
            await expectAsyncThrows { try await runner.start(timeline, playbackRate: rate) }
        }
        let prepareCount = await backend.prepareCallCount()
        XCTAssertEqual(prepareCount, 0)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .idle)
    }

    func testDrivingRequiresOneX() async throws {
        let backend = RecordingBackend()
        let runner = SessionRunner(clock: ManualClock(), backend: backend)
        let timeline = try runtimeDrivingTimeline(duration: 2, distanceMeters: 20)
        await expectAsyncThrows { try await runner.start(timeline, playbackRate: 1.01) }
        let prepareCount = await backend.prepareCallCount()
        XCTAssertEqual(prepareCount, 0)
    }

    func testAtMostOneWriteAndLatestPendingFrame() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        await backend.configure(set: .manual)
        let runner = SessionRunner(clock: clock, backend: backend)
        let timeline = try runtimeTimeline(duration: 10, distanceMeters: 100)

        let start = Task { try await runner.start(timeline, playbackRate: 1) }
        let initialPending = await pumpUntil { await backend.pendingSetCount() == 1 }
        XCTAssertTrue(initialPending)
        _ = await backend.completeNextSet()
        try await start.value

        try await advanceAndSettle(clock: clock, nanoseconds: 500_000_000)
        let firstMovementPending = await pumpUntil { await backend.pendingSetCount() == 1 }
        XCTAssertTrue(firstMovementPending)
        for _ in 0..<3 {
            try await clock.advance(by: 500_000_000)
            await Task.yield()
        }

        let callsBeforeDrain = await backend.setCallCount()
        XCTAssertEqual(callsBeforeDrain, 2, "the blocked writer must not start overlapping writes")
        _ = await backend.completeNextSet()
        let newestStarted = await pumpUntil { await backend.setCallCount() == 3 }
        XCTAssertTrue(newestStarted)
        _ = await backend.completeNextSet()
        let drained = await pumpUntil { await backend.pendingSetCount() == 0 }
        XCTAssertTrue(drained)

        let finalSetCount = await backend.setCallCount()
        XCTAssertEqual(finalSetCount, 3, "missed intermediate frames are replaced rather than queued")
        let maximumInFlight = await backend.maximumInFlightWrites()
        XCTAssertEqual(maximumInFlight, 1)
        let sequences = await backend.setSequences()
        XCTAssertEqual(sequences, Array(0..<3).map(UInt64.init))
    }

    func testAbsoluteDeadlinesDoNotAccumulateLatency() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        await backend.configure(setDelayNanoseconds: 40_000_000)
        let runner = SessionRunner(clock: clock, backend: backend)
        let timeline = try runtimeTimeline(duration: 600, distanceMeters: 6_000)

        try await startRuntimeWithManualTime(
            runner: runner, backend: backend, clock: clock,
            timeline: timeline, playbackRate: 1, extraNanoseconds: 40_000_000
        )

        for step in 1...1_200 {
            try await clock.advance(by: 500_000_000)
            let writeStarted = await pumpUntil { await backend.setCallCount() >= step + 1 }
            XCTAssertTrue(writeStarted, "write for cadence step \(step) did not start")
        }
        try await clock.advance(by: 40_000_000)
        let reachedEnd = await pumpUntil { await snapshotIsPhase(runner, .holding) }
        XCTAssertTrue(reachedEnd)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.legElapsedSeconds, 600, accuracy: 0.000_001)
        XCTAssertEqual(snapshot.planned?.elapsedSeconds, 600)
        let setCount = await backend.setCallCount()
        XCTAssertEqual(setCount, 1_201)
    }

    func testDestinationHeld() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        let timeline = try runtimeTimeline(duration: 1, distanceMeters: 10)
        try await runner.start(timeline, playbackRate: 1)

        try await advanceAndSettle(clock: clock, nanoseconds: 500_000_000)
        try await advanceAndSettle(clock: clock, nanoseconds: 500_000_000)
        let reachedEnd = await pumpUntil { await snapshotIsPhase(runner, .holding) }
        XCTAssertTrue(reachedEnd)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.planned?.coordinate, try runtimeCoordinate(meters: 10))
        XCTAssertEqual(snapshot.lastAcknowledgedCoordinate, try runtimeCoordinate(meters: 10))

        let countAtEnd = await backend.setCallCount()
        try await advanceAndSettle(clock: clock, nanoseconds: 1_000_000_000)
        let countLater = await backend.setCallCount()
        XCTAssertEqual(countLater, countAtEnd)
    }

    func testSingleKnotTimeline() async throws {
        let coordinate = try runtimeCoordinate()
        let knot = PlaybackFrame(elapsedSeconds: 0, coordinate: coordinate, distanceMeters: 0, modeledSpeedMPS: 0)
        let leg = try TimelineLeg(knots: [knot])
        let timeline = try Timeline(source: .recordedGPX, legs: [leg])
        let backend = RecordingBackend()
        let runner = SessionRunner(clock: ManualClock(), backend: backend)

        try await runner.start(timeline, playbackRate: 1)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .holding)
        XCTAssertEqual(snapshot.lastAcknowledgedCoordinate, coordinate)
        let setCount = await backend.setCallCount()
        XCTAssertEqual(setCount, 1)
    }

    func testPreviewDoesNotClaimAcknowledgement() async throws {
        let clock = ManualClock()
        let backend = PreviewBackend()
        let runner = SessionRunner(clock: clock, backend: backend)
        let timeline = try runtimeTimeline(duration: 1, distanceMeters: 10)

        try await runner.start(timeline, playbackRate: 1)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .running)
        XCTAssertTrue(snapshot.isPreviewOnly)
        XCTAssertNil(snapshot.lastAcknowledgedCoordinate)
        XCTAssertNil(snapshot.lastAcknowledgedSequence)

        try await advanceAndSettle(clock: clock, nanoseconds: 1_000_000_000)
        let endReached = await pumpUntil { await snapshotIsPhase(runner, .holding) }
        XCTAssertTrue(endReached)
        let finalSnapshot = await runner.snapshot()
        XCTAssertNil(finalSnapshot.lastAcknowledgedCoordinate)
        XCTAssertNil(finalSnapshot.lastAcknowledgedSequence)
    }

    func testWrongSequenceRejected() async throws {
        let backend = RecordingBackend()
        await backend.configure(set: .wrongSequence)
        let runner = SessionRunner(clock: ManualClock(), backend: backend)
        await expectAsyncThrows { try await runner.start(runtimeTimeline(duration: 2, distanceMeters: 20), playbackRate: 1) }
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .unknown)
        XCTAssertNil(snapshot.lastAcknowledgedCoordinate)
    }

    func testInitialWriteLatencyDoesNotConsumePlayback() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        await backend.configure(prepareDelayNanoseconds: 100_000_000, setDelayNanoseconds: 200_000_000)
        let runner = SessionRunner(clock: clock, backend: backend)
        let timeline = try runtimeTimeline(duration: 10, distanceMeters: 100)

        let start = Task { try await runner.start(timeline, playbackRate: 1) }
        let prepareStarted = await pumpUntil { await backend.prepareCallCount() == 1 }
        XCTAssertTrue(prepareStarted)
        try await clock.advance(by: 100_000_000)
        let writeStarted = await pumpUntil { await backend.setCallCount() == 1 }
        XCTAssertTrue(writeStarted)
        try await clock.advance(by: 200_000_000)
        try await start.value
        try await advanceAndSettle(clock: clock, nanoseconds: 500_000_000)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.legElapsedSeconds, 0.5, accuracy: 0.000_001)
    }

    func testOneHourHasNoAccumulatedWriteDelay() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        await backend.configure(setDelayNanoseconds: 40_000_000)
        let runner = SessionRunner(clock: clock, backend: backend)
        let timeline = try runtimeTimeline(duration: 3_600, distanceMeters: 36_000)

        try await startRuntimeWithManualTime(
            runner: runner, backend: backend, clock: clock,
            timeline: timeline, playbackRate: 1, extraNanoseconds: 40_000_000
        )
        for step in 1...7_200 {
            try await clock.advance(by: 500_000_000)
            let writeStarted = await pumpUntil { await backend.setCallCount() >= step + 1 }
            XCTAssertTrue(writeStarted, "write for cadence step \(step) did not start")
        }
        try await clock.advance(by: 40_000_000)
        let reachedEnd = await pumpUntil { await snapshotIsPhase(runner, .holding) }
        XCTAssertTrue(reachedEnd)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.legElapsedSeconds, 3_600, accuracy: 0.000_001)
    }
}
