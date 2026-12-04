import XCTest
import LocationContracts
@testable import AppModel

@MainActor
final class AppModelTests: XCTestCase {
    private func makeDependencies(
        session: FakeSession,
        importer: FakeImporter = FakeImporter(),
        replay: FakeReplayCompiler = FakeReplayCompiler(),
        driving: FakeDrivingCompiler = FakeDrivingCompiler(),
        routing: FakeRoutingProvider = FakeRoutingProvider()
    ) -> AppDependencies {
        AppDependencies(importer: importer, replay: replay, driving: driving, routing: routing, session: session)
    }

    func testInitialStateDoesNotPrepareOrRequest() async {
        let session = FakeSession()
        let routing = FakeRoutingProvider()
        let model = LocationLabModel(dependencies: makeDependencies(session: session, routing: routing), executionMode: .preview)

        XCTAssertEqual(model.state.mode, .hold)
        XCTAssertEqual(model.state.executionMode, .preview)
        XCTAssertEqual(model.state.session.phase, .idle)
        XCTAssertEqual(model.state.activeSessionKind, .none)
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.hold, 0)
        XCTAssertEqual(counts.start, 0)
        let routingCount = await routing.requestCount()
        XCTAssertEqual(routingCount, 0)
    }

    func testInvalidCoordinateCannotStart() async {
        let session = FakeSession()
        let model = LocationLabModel(dependencies: makeDependencies(session: session), executionMode: .preview)

        XCTAssertThrowsError(try model.setHoldCoordinate(latitudeText: "91", longitudeText: "0"))
        await model.startHold()

        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.hold, 0)
        XCTAssertNotNil(model.state.errorMessage)
        XCTAssertEqual(model.state.activeSessionKind, .none)
    }

    func testHoldRequiresExplicitStart() async throws {
        let session = FakeSession()
        let model = LocationLabModel(dependencies: makeDependencies(session: session), executionMode: .preview)

        try model.setHoldCoordinate(latitudeText: "37.0", longitudeText: "-122.0")

        XCTAssertEqual(model.state.holdCoordinate, fixtureCoordinate())
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.hold, 0)
        XCTAssertEqual(model.state.activeSessionKind, .none)
    }

    func testActiveSessionCannotBeSilentlyReplaced() async throws {
        let session = FakeSession()
        let model = LocationLabModel(dependencies: makeDependencies(session: session), executionMode: .preview)
        try model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")
        await model.startHold()
        var counts = await session.invocationCounts()
        XCTAssertEqual(counts.hold, 1)

        try model.setHoldCoordinate(latitudeText: "38", longitudeText: "-123")
        await model.startHold()

        counts = await session.invocationCounts()
        XCTAssertEqual(counts.hold, 1)
        XCTAssertNotNil(model.state.errorMessage)
        XCTAssertEqual(model.state.activeSessionKind, .hold)
    }

    func testSessionSnapshotSeparatesPlannedAndAck() async {
        let session = FakeSession()
        let planned = fixtureCoordinate(10, 10)
        let acknowledged = fixtureCoordinate(20, 20)
        await session.setSnapshot(SessionSnapshot(
            phase: .running,
            generation: 3,
            planned: fixtureFrame(coordinate: planned),
            lastAcknowledgedCoordinate: acknowledged,
            lastAcknowledgedSequence: 9,
            isPreviewOnly: false
        ))
        let model = LocationLabModel(dependencies: makeDependencies(session: session), executionMode: .preview)

        await model.refreshSnapshot()

        XCTAssertEqual(model.state.session.planned?.coordinate, planned)
        XCTAssertEqual(model.state.session.lastAcknowledgedCoordinate, acknowledged)
        XCTAssertEqual(model.state.session.lastAcknowledgedSequence, 9)
        XCTAssertNotEqual(model.state.session.planned?.coordinate, model.state.session.lastAcknowledgedCoordinate)
    }

    func testPreviewNeverClaimsDevice() async throws {
        let session = FakeSession()
        let model = LocationLabModel(dependencies: makeDependencies(session: session), executionMode: .preview)
        try model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")

        await model.startHold()

        XCTAssertEqual(model.state.executionMode, .preview)
        XCTAssertTrue(model.state.session.isPreviewOnly)
        XCTAssertFalse(model.state.claimsRealDevice)
        XCTAssertEqual(model.state.activeSessionKind, .hold)
    }

    func testUnavailableDeviceCannotStart() async throws {
        let session = FakeSession()
        let model = LocationLabModel(
            dependencies: makeDependencies(session: session),
            executionMode: .deviceUnavailable(reason: "Developer transport unavailable")
        )
        try model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")

        await model.startHold()

        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.hold, 0)
        XCTAssertEqual(model.state.activeSessionKind, .none)
        XCTAssertNotNil(model.state.errorMessage)
    }

    func testStopUnknownIsPersistent() async throws {
        let session = FakeSession()
        await session.setStopOutcome(.unknown)
        let model = LocationLabModel(dependencies: makeDependencies(session: session), executionMode: .preview)
        try model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")
        await model.startHold()

        await model.stop()
        XCTAssertEqual(model.state.session.stopOutcome, .unknown)
        XCTAssertEqual(model.state.session.phase, .unknown)
        XCTAssertNotNil(model.state.clearOutcomeMessage)

        try model.setHoldCoordinate(latitudeText: "38", longitudeText: "-123")
        await model.startHold()
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.hold, 1)
        XCTAssertEqual(model.state.session.phase, .unknown)
    }

    func testStaleHoldResponseIgnored() async throws {
        let session = FakeSession()
        let gate = AsyncGate()
        await session.setHoldGate(gate)
        await session.setStopOutcome(.unknown)
        let model = LocationLabModel(dependencies: makeDependencies(session: session), executionMode: .preview)
        try model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")

        let startTask = Task { await model.startHold() }
        var holdCount = 0
        for _ in 0..<100 {
            holdCount = await session.invocationCounts().hold
            if holdCount > 0 { break }
            await Task.yield()
        }
        XCTAssertEqual(holdCount, 1)

        await model.stop()
        await gate.open()
        await startTask.value

        XCTAssertEqual(model.state.session.phase, .unknown)
        XCTAssertEqual(model.state.session.stopOutcome, .unknown)
        XCTAssertEqual(model.state.activeSessionKind, .none)
    }
}
