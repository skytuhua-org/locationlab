import XCTest
import LocationContracts
import DeviceRuntime

final class SessionHeartbeatTests: XCTestCase, @unchecked Sendable {
    func testHoldReassertsCoordinateWithoutChangingPhaseOrMessage() async throws {
        let clock = ManualClock()
        let backend = RecoveryBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        let heldCoordinate = try runtimeCoordinate(meters: 3)
        try await runner.hold(heldCoordinate)

        let heartbeatScheduled = await waitForDeadline(clock, 3_000_000_000)
        XCTAssertTrue(heartbeatScheduled)
        try await clock.advance(by: 3_000_000_000)
        let heartbeatWritten = await waitForCoordinateCount(backend, 2)
        XCTAssertTrue(heartbeatWritten)

        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .holding)
        XCTAssertEqual(snapshot.message, "Coordinate is held by the active service session.")
        let coordinates = await backend.coordinates()
        XCTAssertEqual(coordinates, [heldCoordinate, heldCoordinate])
    }

    func testPausedTimelineReassertsFrozenCoordinateAndElapsedTime() async throws {
        let clock = ManualClock()
        let backend = RecoveryBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        let timeline = try runtimeTimeline(duration: 10, distanceMeters: 100)
        try await runner.start(timeline, playbackRate: 1)

        let producerScheduled = await waitForDeadline(clock, 500_000_000)
        XCTAssertTrue(producerScheduled)
        let heartbeatScheduled = await waitForDeadline(clock, 3_000_000_000)
        XCTAssertTrue(heartbeatScheduled)
        try await clock.advance(by: 500_000_000)
        let producerWritten = await waitForCoordinateCount(backend, 2)
        XCTAssertTrue(producerWritten)
        await runner.pause()
        let paused = await runner.snapshot()
        let frozenFrame = try XCTUnwrap(paused.planned)
        let coordinatesBeforeHeartbeat = await backend.coordinates()

        try await clock.advance(by: 2_500_000_000)
        let heartbeatWritten = await waitForCoordinateCount(backend, 3)
        XCTAssertTrue(heartbeatWritten)
        let afterHeartbeat = await runner.snapshot()
        let coordinates = await backend.coordinates()

        XCTAssertEqual(afterHeartbeat.phase, .paused)
        XCTAssertEqual(afterHeartbeat.legElapsedSeconds, paused.legElapsedSeconds, accuracy: 0.000_001)
        XCTAssertEqual(afterHeartbeat.planned, paused.planned)
        XCTAssertEqual(afterHeartbeat.message, paused.message)
        XCTAssertEqual(coordinates, coordinatesBeforeHeartbeat + [frozenFrame.coordinate])
    }

    func testEndpointHoldReassertsFinalCoordinateAcrossMultipleTicks() async throws {
        let clock = ManualClock()
        let backend = RecoveryBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        let timeline = try runtimeTimeline(duration: 1, distanceMeters: 10)
        let finalCoordinate = timeline.legs[0].frame(at: 1).coordinate
        try await runner.start(timeline, playbackRate: 1)

        let halfSecondScheduled = await waitForDeadline(clock, 500_000_000)
        XCTAssertTrue(halfSecondScheduled)
        let firstHeartbeatScheduled = await waitForDeadline(clock, 3_000_000_000)
        XCTAssertTrue(firstHeartbeatScheduled)
        try await clock.advance(by: 500_000_000)
        let firstMovementWritten = await waitForCoordinateCount(backend, 2)
        XCTAssertTrue(firstMovementWritten)
        let endpointScheduled = await waitForDeadline(clock, 1_000_000_000)
        XCTAssertTrue(endpointScheduled)
        try await clock.advance(by: 500_000_000)
        let endpointReached = await pumpUntil { await snapshotIsPhase(runner, .holding) }
        XCTAssertTrue(endpointReached)
        let endpointWritten = await waitForCoordinateCount(backend, 3)
        XCTAssertTrue(endpointWritten)

        try await clock.advance(by: 2_000_000_000)
        let firstHeartbeatWritten = await waitForCoordinateCount(backend, 4)
        XCTAssertTrue(firstHeartbeatWritten)
        let secondHeartbeatScheduled = await waitForDeadline(clock, 6_000_000_000)
        XCTAssertTrue(secondHeartbeatScheduled)
        try await clock.advance(by: 3_000_000_000)
        let secondHeartbeatWritten = await waitForCoordinateCount(backend, 5)
        XCTAssertTrue(secondHeartbeatWritten)

        let coordinates = await backend.coordinates()
        XCTAssertEqual(Array(coordinates.suffix(3)), Array(repeating: finalCoordinate, count: 3))
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .holding)
    }

    func testHoldingHeartbeatFailureRecoversAndReassertsHold() async throws {
        let clock = ManualClock()
        let backend = RecoveryBackend(clock: clock, failingSequences: [1])
        let runner = SessionRunner(clock: clock, backend: backend)
        let heldCoordinate = try runtimeCoordinate(meters: 4)
        try await runner.hold(heldCoordinate)

        let heartbeatScheduled = await waitForDeadline(clock, 3_000_000_000)
        XCTAssertTrue(heartbeatScheduled)
        try await clock.advance(by: 3_000_000_000)
        let recoveryStarted = await pumpUntil {
            let snapshot = await runner.snapshot()
            return snapshot.phase == .paused && snapshot.message == "Reconnecting to iPhone…"
        }
        XCTAssertTrue(recoveryStarted)
        let prepared = await pumpUntil { await backend.prepareCallCount() == 2 }
        XCTAssertTrue(prepared)
        let holdRestored = await pumpUntil {
            let snapshot = await runner.snapshot()
            return snapshot.phase == .holding && snapshot.message == "Coordinate is held by the active service session."
        }
        XCTAssertTrue(holdRestored)
        let coordinates = await backend.coordinates()
        XCTAssertEqual(coordinates, [heldCoordinate, heldCoordinate, heldCoordinate])
    }

    func testBoundaryHeartbeatFailureStillMarksSessionUnknown() async throws {
        let clock = ManualClock()
        let backend = RecoveryBackend(clock: clock, failingSequences: [3])
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(runtimeTwoLegTimeline(firstDuration: 1, secondDuration: 1), playbackRate: 1)

        let halfSecondScheduled = await waitForDeadline(clock, 500_000_000)
        XCTAssertTrue(halfSecondScheduled)
        let heartbeatScheduled = await waitForDeadline(clock, 3_000_000_000)
        XCTAssertTrue(heartbeatScheduled)
        try await clock.advance(by: 500_000_000)
        let firstMovementWritten = await waitForCoordinateCount(backend, 2)
        XCTAssertTrue(firstMovementWritten)
        let endpointScheduled = await waitForDeadline(clock, 1_000_000_000)
        XCTAssertTrue(endpointScheduled)
        try await clock.advance(by: 500_000_000)
        let boundaryReached = await pumpUntil {
            await snapshotIsPhase(runner, .awaitingBoundaryConfirmation)
        }
        XCTAssertTrue(boundaryReached)

        try await clock.advance(by: 2_000_000_000)
        let becameUnknown = await pumpUntil { await snapshotIsPhase(runner, .unknown) }
        XCTAssertTrue(becameUnknown)
        let snapshot = await runner.snapshot()
        let prepareCount = await backend.prepareCallCount()
        XCTAssertEqual(snapshot.message, "A location write did not reach a trustworthy outcome.")
        XCTAssertEqual(prepareCount, 1)
    }

    func testPausedHeartbeatFailureRecoversWithoutAutoResumingThenReasserts() async throws {
        let clock = ManualClock()
        let backend = RecoveryBackend(clock: clock, failingSequences: [1])
        let runner = SessionRunner(clock: clock, backend: backend)
        let timeline = try runtimeTimeline(duration: 10, distanceMeters: 100)
        try await runner.start(timeline, playbackRate: 1)
        await runner.pause()
        let paused = await runner.snapshot()
        let frozenFrame = try XCTUnwrap(paused.planned)

        let heartbeatScheduled = await waitForDeadline(clock, 3_000_000_000)
        XCTAssertTrue(heartbeatScheduled)
        try await clock.advance(by: 3_000_000_000)
        let prepared = await pumpUntil { await backend.prepareCallCount() == 2 }
        XCTAssertTrue(prepared)
        let recoveryFinished = await pumpUntil {
            let snapshot = await runner.snapshot()
            return snapshot.phase == .paused && snapshot.message == "Playback is paused."
        }
        XCTAssertTrue(recoveryFinished)

        let secondHeartbeatScheduled = await waitForDeadline(clock, 6_000_000_000)
        XCTAssertTrue(secondHeartbeatScheduled)
        try await clock.advance(by: 3_000_000_000)
        let heartbeatWritten = await waitForCoordinateCount(backend, 3)
        XCTAssertTrue(heartbeatWritten)
        let afterHeartbeat = await runner.snapshot()
        let coordinates = await backend.coordinates()

        XCTAssertEqual(afterHeartbeat.phase, .paused)
        XCTAssertEqual(afterHeartbeat.legElapsedSeconds, paused.legElapsedSeconds, accuracy: 0.000_001)
        XCTAssertEqual(afterHeartbeat.planned, paused.planned)
        XCTAssertEqual(coordinates, [frozenFrame.coordinate, frozenFrame.coordinate, frozenFrame.coordinate])
    }

    func testStopCancelsHeartbeatWrites() async throws {
        let clock = ManualClock()
        let backend = RecoveryBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.hold(runtimeCoordinate())

        let heartbeatScheduled = await waitForDeadline(clock, 3_000_000_000)
        XCTAssertTrue(heartbeatScheduled)
        let outcome = await runner.stopAndClear()
        XCTAssertEqual(outcome, .serviceAcknowledged)
        let heartbeatCancelled = await pumpUntil {
            !(await clock.registeredDeadlines().contains(3_000_000_000))
        }
        XCTAssertTrue(heartbeatCancelled)
        try await clock.advance(by: 6_000_000_000)
        for _ in 0..<20 { await Task.yield() }
        let coordinates = await backend.coordinates()
        XCTAssertEqual(coordinates.count, 1)
    }

    func testRunningTimelineUsesOnlyProducerWrites() async throws {
        let clock = ManualClock()
        let backend = RecoveryBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        let timeline = try runtimeTimeline(duration: 10, distanceMeters: 100)
        try await runner.start(timeline, playbackRate: 1)

        for step in 1...6 {
            let deadline = UInt64(step) * 500_000_000
            let scheduled = await waitForDeadline(clock, deadline)
            XCTAssertTrue(scheduled)
            try await clock.advance(by: 500_000_000)
            let producerWritten = await waitForCoordinateCount(backend, step + 1)
            XCTAssertTrue(producerWritten)
        }
        let heartbeatNextTickScheduled = await waitForDeadline(clock, 6_000_000_000)
        XCTAssertTrue(heartbeatNextTickScheduled)

        let expectedCoordinates = [timeline.legs[0].frame(at: 0).coordinate]
            + (1...6).map { timeline.legs[0].frame(at: Double($0) * 0.5).coordinate }
        let coordinates = await backend.coordinates()
        let snapshot = await runner.snapshot()
        XCTAssertEqual(coordinates, expectedCoordinates)
        XCTAssertEqual(snapshot.phase, .running)
    }

    private func waitForDeadline(_ clock: ManualClock, _ deadline: UInt64) async -> Bool {
        await pumpUntil { await clock.registeredDeadlines().contains(deadline) }
    }

    private func waitForCoordinateCount(_ backend: RecoveryBackend, _ count: Int) async -> Bool {
        await pumpUntil { await backend.coordinates().count >= count }
    }
}
