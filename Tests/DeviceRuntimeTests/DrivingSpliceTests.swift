import XCTest
import LocationContracts
import DeviceRuntime

final class DrivingSpliceTests: XCTestCase, @unchecked Sendable {
    private func startedRunner(duration: Double = 30) async throws -> (SessionRunner, RecordingBackend, ManualClock) {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        let runner = SessionRunner(clock: clock, backend: backend)
        try await runner.start(try runtimeDrivingTimeline(duration: duration, distanceMeters: duration * 10), playbackRate: 1)
        try await advanceAndSettle(clock: clock, nanoseconds: 500_000_000)
        let boundaryWriteCompleted = await pumpUntil {
            let snapshot = await runner.snapshot()
            return (snapshot.lastAcknowledgedSequence ?? 0) >= 1
        }
        XCTAssertTrue(boundaryWriteCompleted)
        return (runner, backend, clock)
    }

    private func suffix(matching anchor: DrivingSpliceAnchor, endElapsed: Double = 10, endMeters: Double = 300) throws -> TimelineLeg {
        guard let speed = anchor.frame.modeledSpeedMPS else { throw ContractError.invalidTimeline }
        return try TimelineLeg(knots: [
            PlaybackFrame(elapsedSeconds: 0, coordinate: anchor.frame.coordinate,
                          distanceMeters: anchor.frame.distanceMeters, modeledSpeedMPS: speed,
                          modeledCourseDegrees: anchor.frame.modeledCourseDegrees),
            try runtimeFrame(elapsed: endElapsed, meters: endMeters, speed: 0)
        ])
    }

    func testAnchorUsesFutureFrameAndRevision() async throws {
        let (runner, _, _) = try await startedRunner()
        let before = await runner.snapshot()
        let anchor = try await runner.drivingSpliceAnchor(leadSeconds: 3)
        XCTAssertEqual(anchor.generation, before.generation)
        XCTAssertEqual(anchor.revision, before.timelineRevision)
        XCTAssertEqual(anchor.frame.elapsedSeconds, 3.5, accuracy: 0.000_001)
        XCTAssertNotNil(anchor.frame.modeledSpeedMPS)
        let after = await runner.snapshot()
        XCTAssertEqual(before, after)
    }

    func testAnchorRejectedForGPXOrPaused() async throws {
        let clock = ManualClock()
        let backend = RecordingBackend(clock: clock)
        let gpx = SessionRunner(clock: clock, backend: backend)
        try await gpx.start(runtimeTimeline(duration: 30), playbackRate: 1)
        await expectAsyncThrows { try await gpx.drivingSpliceAnchor(leadSeconds: 3) } verify: { error in
            XCTAssertEqual(error as? RuntimeError, .invalidSessionState)
        }

        let (runner, _, _) = try await startedRunner()
        await runner.pause()
        await expectAsyncThrows { try await runner.drivingSpliceAnchor(leadSeconds: 3) } verify: { error in
            XCTAssertEqual(error as? RuntimeError, .invalidSessionState)
        }
    }

    func testSplicePreservesPrefixAndAbsoluteTime() async throws {
        let (runner, _, _) = try await startedRunner()
        let anchor = try await runner.drivingSpliceAnchor(leadSeconds: 3)
        let oldPlanned = await runner.snapshot().planned
        let newSuffix = try suffix(matching: anchor, endElapsed: 8, endMeters: 300)
        try await runner.replaceDrivingRemainder(anchor: anchor, suffix: newSuffix)
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.timelineRevision, anchor.revision + 1)
        XCTAssertEqual(snapshot.planned, oldPlanned)
        XCTAssertEqual(snapshot.legElapsedSeconds, 0.5, accuracy: 0.000_001)
    }

    func testSpliceDoesNotResetSequence() async throws {
        let (runner, backend, clock) = try await startedRunner()
        let anchor = try await runner.drivingSpliceAnchor(leadSeconds: 3)
        try await runner.replaceDrivingRemainder(anchor: anchor, suffix: self.suffix(matching: anchor))
        try await advanceAndSettle(clock: clock, nanoseconds: 500_000_000)
        let settled = await pumpUntil { await backend.setCallCount() >= 2 }
        XCTAssertTrue(settled)
        let sequences = await backend.setSequences()
        XCTAssertEqual(sequences, Array(0..<UInt64(sequences.count)))
        XCTAssertGreaterThan(sequences.count, 1)
    }

    func testStaleRevisionOrGenerationRejected() async throws {
        let (runner, _, _) = try await startedRunner()
        let anchor = try await runner.drivingSpliceAnchor(leadSeconds: 3)
        let good = try suffix(matching: anchor)
        var staleGeneration = anchor
        staleGeneration = DrivingSpliceAnchor(generation: anchor.generation + 1, revision: anchor.revision, frame: anchor.frame)
        await expectAsyncThrows { try await runner.replaceDrivingRemainder(anchor: staleGeneration, suffix: good) } verify: { error in
            XCTAssertEqual(error as? ContractError, .staleProposal)
        }
        try await runner.replaceDrivingRemainder(anchor: anchor, suffix: good)
        await expectAsyncThrows { try await runner.replaceDrivingRemainder(anchor: anchor, suffix: good) } verify: { error in
            XCTAssertEqual(error as? ContractError, .staleProposal)
        }
    }

    func testExpiredAnchorRejectedAndTimelineUnchanged() async throws {
        let (runner, _, clock) = try await startedRunner()
        let anchor = try await runner.drivingSpliceAnchor(leadSeconds: 1)
        try await advanceAndSettle(clock: clock, nanoseconds: 1_000_000_000)
        let before = await runner.snapshot()
        await expectAsyncThrows { try await runner.replaceDrivingRemainder(anchor: anchor, suffix: self.suffix(matching: anchor)) } verify: { error in
            XCTAssertEqual(error as? ContractError, .staleProposal)
        }
        let after = await runner.snapshot()
        XCTAssertEqual(after.timelineRevision, before.timelineRevision)
    }

    func testMismatchedFirstOrLastCoordinateRejected() async throws {
        let (runner, _, _) = try await startedRunner()
        let anchor = try await runner.drivingSpliceAnchor(leadSeconds: 3)
        var bad = try suffix(matching: anchor)
        bad = try TimelineLeg(knots: [
            try runtimeFrame(elapsed: 0, meters: anchor.frame.distanceMeters + 0.02, speed: anchor.frame.modeledSpeedMPS),
            try runtimeFrame(elapsed: 10, meters: 300, speed: 0)
        ])
        await expectAsyncThrows { try await runner.replaceDrivingRemainder(anchor: anchor, suffix: bad) } verify: { error in
            XCTAssertEqual(error as? ContractError, .invalidTimeline)
        }
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.timelineRevision, anchor.revision)
    }

    func testSpeedDiscontinuityRejected() async throws {
        let (runner, _, _) = try await startedRunner()
        let anchor = try await runner.drivingSpliceAnchor(leadSeconds: 3)
        let speed = (anchor.frame.modeledSpeedMPS ?? 0) + 0.02
        let bad = try TimelineLeg(knots: [
            PlaybackFrame(elapsedSeconds: 0, coordinate: anchor.frame.coordinate,
                          distanceMeters: anchor.frame.distanceMeters, modeledSpeedMPS: speed,
                          modeledCourseDegrees: anchor.frame.modeledCourseDegrees),
            try runtimeFrame(elapsed: 10, meters: 300, speed: 0)
        ])
        await expectAsyncThrows { try await runner.replaceDrivingRemainder(anchor: anchor, suffix: bad) } verify: { error in
            XCTAssertEqual(error as? ContractError, .invalidTimeline)
        }
    }

    func testInvalidSuffixNoStateMutation() async throws {
        let (runner, _, _) = try await startedRunner()
        let anchor = try await runner.drivingSpliceAnchor(leadSeconds: 3)
        let invalid = try TimelineLeg(knots: [
            PlaybackFrame(elapsedSeconds: 0, coordinate: anchor.frame.coordinate,
                          distanceMeters: anchor.frame.distanceMeters, modeledSpeedMPS: anchor.frame.modeledSpeedMPS),
            try runtimeFrame(elapsed: 10, meters: 300, speed: 1)
        ], sourceGapBeforeSeconds: 1)
        await expectAsyncThrows { try await runner.replaceDrivingRemainder(anchor: anchor, suffix: invalid) } verify: { error in
            XCTAssertEqual(error as? ContractError, .invalidTimeline)
        }
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.timelineRevision, anchor.revision)
        XCTAssertEqual(snapshot.phase, .running)
    }


    func testExpiredDuringSpliceConstructionRejected() async throws {
        let (runner, _, clock) = try await startedRunner()
        let anchor = try await runner.drivingSpliceAnchor(leadSeconds: 1)
        await clock.pauseNowRequests()
        let replacement = Task { try await runner.replaceDrivingRemainder(anchor: anchor, suffix: self.suffix(matching: anchor)) }
        try await clock.advance(by: 1_000_000_000)
        await clock.resumeNowRequests()
        await expectAsyncThrows { try await replacement.value } verify: { error in
            XCTAssertEqual(error as? ContractError, .staleProposal)
        }
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.timelineRevision, anchor.revision)
    }

    func testCommittedSpliceIsNotReportedAsCancelled() async throws {
        let (runner, _, _) = try await startedRunner()
        let anchor = try await runner.drivingSpliceAnchor(leadSeconds: 3)
        let replacement = Task { try await runner.replaceDrivingRemainder(anchor: anchor, suffix: self.suffix(matching: anchor)) }
        replacement.cancel()
        try await replacement.value
        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.timelineRevision, anchor.revision + 1)
    }

    func testPureSplicerBuildsExpectedKnots() async throws {
        let oldLeg = try TimelineLeg(knots: [
            try runtimeFrame(elapsed: 0, meters: 0, speed: 10),
            try runtimeFrame(elapsed: 5, meters: 50, speed: 9),
            try runtimeFrame(elapsed: 10, meters: 100, speed: 0)
        ])
        let anchorFrame = oldLeg.frame(at: 7)
        let anchor = DrivingSpliceAnchor(generation: 1, revision: 0, frame: anchorFrame)
        let suffix = try TimelineLeg(knots: [
            PlaybackFrame(elapsedSeconds: 0, coordinate: anchorFrame.coordinate, distanceMeters: anchorFrame.distanceMeters,
                          modeledSpeedMPS: anchorFrame.modeledSpeedMPS, modeledCourseDegrees: anchorFrame.modeledCourseDegrees),
            try runtimeFrame(elapsed: 4, meters: 100, speed: 0)
        ])
        let combined = try SessionTimelineSplicer.splice(oldLeg: oldLeg, anchorFrame: anchor.frame, suffix: suffix)
        XCTAssertEqual(combined.knots.map(\.elapsedSeconds), [0, 5, 7, 11])
        XCTAssertEqual(combined.knots[2], anchorFrame)
        XCTAssertEqual(combined.knots.last?.distanceMeters, 100)
    }

    func testCombinedSpliceResourceLimit() async throws {
        let oldKnots = try (0..<250_000).map { index in
            try runtimeFrame(elapsed: Double(index) / 10, meters: Double(index) / 10, speed: index == 249_999 ? 0 : 1)
        }
        let oldLeg = try TimelineLeg(knots: oldKnots)
        let frame = oldLeg.frame(at: 24_999.85)
        var suffixKnots = [PlaybackFrame]()
        suffixKnots.reserveCapacity(250_002)
        for index in 0..<250_002 {
            let fraction = Double(index) / 250_001
            let meters = frame.distanceMeters + (24_999.9 - frame.distanceMeters) * fraction
            suffixKnots.append(PlaybackFrame(
                elapsedSeconds: Double(index) / 1_000_000,
                coordinate: try runtimeCoordinate(meters: meters),
                distanceMeters: meters,
                modeledSpeedMPS: index == 250_001 ? 0 : 1,
                modeledCourseDegrees: 0
            ))
        }
        let suffix = try TimelineLeg(knots: suffixKnots)
        XCTAssertThrowsError(try SessionTimelineSplicer.splice(oldLeg: oldLeg, anchorFrame: frame, suffix: suffix)) { error in
            XCTAssertEqual(error as? ContractError, .invalidTimeline)
        }
    }
}
