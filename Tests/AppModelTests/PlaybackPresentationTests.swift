import Foundation
import XCTest
import LocationContracts
@testable import AppModel

@MainActor
final class PlaybackPresentationTests: XCTestCase {
    private func makeTimeline(duration: Double = 100) -> Timeline {
        let start = fixtureCoordinate(37, -122)
        let end = fixtureCoordinate(37.001, -122)
        let leg = try! TimelineLeg(knots: [
            PlaybackFrame(elapsedSeconds: 0, coordinate: start, distanceMeters: 0, modeledSpeedMPS: 1, modeledCourseDegrees: 0),
            PlaybackFrame(elapsedSeconds: duration, coordinate: end, distanceMeters: duration, modeledSpeedMPS: 0, modeledCourseDegrees: 0)
        ])
        return try! Timeline(source: .generatedDriving, legs: [leg])
    }

    private func makeRecordedTimeline(distance: Double = 100, duration: Double = 10) throws -> Timeline {
        let coordinate = fixtureCoordinate(37, -122)
        let leg = try TimelineLeg(knots: [
            PlaybackFrame(elapsedSeconds: 0, coordinate: coordinate, distanceMeters: 0),
            PlaybackFrame(elapsedSeconds: duration, coordinate: coordinate, distanceMeters: distance)
        ])
        return try Timeline(source: .recordedGPX, legs: [leg])
    }

    func testRecordedPresentationSpeedDerivesConstantSpeed() throws {
        let timeline = try makeRecordedTimeline()
        let frame = timeline.legs[0].frame(at: 8)

        let speed = try XCTUnwrap(timeline.presentationSpeedMPS(for: frame, legIndex: 0))
        XCTAssertEqual(speed, 10, accuracy: 0.001)
    }

    func testRecordedPresentationSpeedReturnsZeroForStationarySpan() throws {
        let timeline = try makeRecordedTimeline(distance: 0)
        let frame = timeline.legs[0].frame(at: 8)

        let speed = try XCTUnwrap(timeline.presentationSpeedMPS(for: frame, legIndex: 0))
        XCTAssertEqual(speed, 0, accuracy: 0.001)
    }

    func testRecordedPresentationSpeedUsesShortWindowNearStart() throws {
        let timeline = try makeRecordedTimeline()
        let frame = timeline.legs[0].frame(at: 0.75)
        let tooEarlyFrame = timeline.legs[0].frame(at: 0.49)

        let speed = try XCTUnwrap(timeline.presentationSpeedMPS(for: frame, legIndex: 0))
        XCTAssertEqual(speed, 10, accuracy: 0.001)
        XCTAssertNil(timeline.presentationSpeedMPS(for: tooEarlyFrame, legIndex: 0))
    }

    func testRecordedPresentationSpeedPrefersModeledFrameSpeed() throws {
        let timeline = try makeRecordedTimeline()
        let frame = PlaybackFrame(
            elapsedSeconds: 5,
            coordinate: fixtureCoordinate(37, -122),
            distanceMeters: 50,
            modeledSpeedMPS: 4.25
        )

        let speed = try XCTUnwrap(timeline.presentationSpeedMPS(for: frame, legIndex: 0))
        XCTAssertEqual(speed, 4.25, accuracy: 0.001)
    }

    private func makeSuffix(anchor: PlaybackFrame, duration: Double = 120, final: PlaybackFrame) -> TimelineLeg {
        try! TimelineLeg(knots: [
            PlaybackFrame(elapsedSeconds: 0, coordinate: anchor.coordinate, distanceMeters: anchor.distanceMeters, modeledSpeedMPS: anchor.modeledSpeedMPS, modeledCourseDegrees: anchor.modeledCourseDegrees),
            PlaybackFrame(elapsedSeconds: duration, coordinate: final.coordinate, distanceMeters: final.distanceMeters, modeledSpeedMPS: 0, modeledCourseDegrees: anchor.modeledCourseDegrees)
        ])
    }

    private func settle() async {
        for _ in 0..<30 { await Task.yield() }
    }

    private func makeStartedModel(clock: ManualMonotonicClock, timeline: Timeline, suffix: TimelineLeg, anchorFrame: PlaybackFrame) async -> (LocationLabModel, FakeSession, FakeRoutingProvider, FakeDrivingCompiler) {
        let session = FakeSession()
        let routing = FakeRoutingProvider()
        let driving = FakeDrivingCompiler()
        let route = fixtureRoutePlan()
        await routing.pushResponse(.success(route))
        await routing.pushResponse(.success(route))
        driving.setCompileResult(.success(DrivingResult(timeline: timeline, warnings: [])))
        driving.setRemainingResult(.success(suffix))
        await session.setAnchor(DrivingSpliceAnchor(generation: 1, revision: 1, frame: anchorFrame))
        let model = LocationLabModel(
            dependencies: AppDependencies(importer: FakeImporter(), replay: FakeReplayCompiler(), driving: driving, routing: routing, session: session),
            executionMode: .preview,
            mode: .drive,
            trafficRefreshOptIn: true,
            refreshClock: clock
        )
        try! model.setRouteEndpoints(originLatitudeText: "37", originLongitudeText: "-122", destinationLatitudeText: "37.001", destinationLongitudeText: "-122")
        await model.calculateRoute()
        model.confirmDrivingStartAtOrigin()
        await model.startDriving()
        await settle()
        return (model, session, routing, driving)
    }

    private func setElapsed(_ elapsed: Double, session: FakeSession) async {
        let current = await session.snapshot()
        await session.setSnapshot(SessionSnapshot(
            phase: current.phase, generation: current.generation, timelineRevision: current.timelineRevision,
            legIndex: current.legIndex, legElapsedSeconds: elapsed, planned: current.planned,
            lastAcknowledgedCoordinate: current.lastAcknowledgedCoordinate, lastAcknowledgedSequence: current.lastAcknowledgedSequence,
            isPreviewOnly: current.isPreviewOnly, stopOutcome: current.stopOutcome, message: current.message
        ))
    }

    func testSuccessfulSpliceUpdatesRemainingDuration() async throws {
        let timeline = makeTimeline()
        let leg = timeline.legs[0]
        let anchorFrame = leg.frame(at: 20)
        let suffix = makeSuffix(anchor: anchorFrame, final: leg.frame(at: 100))
        let clock = ManualMonotonicClock()
        let (model, session, _, _) = await makeStartedModel(clock: clock, timeline: timeline, suffix: suffix, anchorFrame: anchorFrame)

        await clock.advance(by: 120)
        await settle()
        await setElapsed(15, session: session)
        await model.refreshSnapshot()

        XCTAssertEqual(model.state.activePlaybackTotalDuration, 140)
        XCTAssertEqual(model.state.activePlaybackRemainingDuration, 125)
        XCTAssertTrue(model.state.playbackProgressIsVisible)
    }

    func testRejectedSpliceKeepsOldDuration() async throws {
        let timeline = makeTimeline()
        let leg = timeline.legs[0]
        let anchorFrame = leg.frame(at: 20)
        let suffix = makeSuffix(anchor: anchorFrame, final: leg.frame(at: 100))
        let clock = ManualMonotonicClock()
        let (model, session, _, _) = await makeStartedModel(clock: clock, timeline: timeline, suffix: suffix, anchorFrame: anchorFrame)
        await session.pushReplacementError(ContractError.staleProposal)
        await session.pushReplacementError(ContractError.staleProposal)

        await clock.advance(by: 120)
        await settle()
        await setElapsed(15, session: session)
        await model.refreshSnapshot()

        XCTAssertEqual(model.state.activePlaybackTotalDuration, 100)
        XCTAssertEqual(model.state.activePlaybackRemainingDuration, 85)
    }

    func testPauseAfterCommitStillReconcilesRevision() async throws {
        let timeline = makeTimeline()
        let leg = timeline.legs[0]
        let anchorFrame = leg.frame(at: 20)
        let suffix = makeSuffix(anchor: anchorFrame, final: leg.frame(at: 100))
        let clock = ManualMonotonicClock()
        let (model, session, _, _) = await makeStartedModel(clock: clock, timeline: timeline, suffix: suffix, anchorFrame: anchorFrame)

        await clock.advance(by: 120)
        await settle()
        await setElapsed(15, session: session)
        await model.pause()

        XCTAssertEqual(model.state.activeTimelineRevision, 2)
        XCTAssertEqual(model.state.activePlaybackTotalDuration, 140)
        XCTAssertEqual(model.state.activePlaybackRemainingDuration, 125)
    }

    func testRevisionMismatchHidesProgress() async throws {
        let timeline = makeTimeline()
        let leg = timeline.legs[0]
        let anchorFrame = leg.frame(at: 20)
        let suffix = makeSuffix(anchor: anchorFrame, final: leg.frame(at: 100))
        let clock = ManualMonotonicClock()
        let (model, session, _, _) = await makeStartedModel(clock: clock, timeline: timeline, suffix: suffix, anchorFrame: anchorFrame)
        let current = await session.snapshot()
        await session.setSnapshot(SessionSnapshot(phase: .running, generation: current.generation, timelineRevision: current.timelineRevision + 1, legElapsedSeconds: 15, isPreviewOnly: true))

        await model.refreshSnapshot()

        XCTAssertFalse(model.state.playbackProgressIsVisible)
        XCTAssertNil(model.state.activePlaybackRemainingDuration)
    }
}
