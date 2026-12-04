import Foundation
import XCTest
import LocationContracts
@testable import AppModel

private final class FakeRecoveryMarkerPersisting: RecoveryMarkerPersisting {
    private(set) var value: Bool
    private(set) var writes: [Bool] = []
    var readError: Error?
    var writeError: Error?
    private let eventLog: LockedBox<[String]>?

    init(initialValue: Bool = false, eventLog: LockedBox<[String]>? = nil) {
        value = initialValue
        self.eventLog = eventLog
    }

    func isRecoveryRequired() throws -> Bool {
        if let readError { throw readError }
        return value
    }

    func setRecoveryRequired(_ required: Bool) throws {
        if let writeError { throw writeError }
        value = required
        writes.append(required)
        eventLog?.withValue { $0.append(required ? "marker:true" : "marker:false") }
    }
}

private actor OrderedSession: SessionControlling {
    private let inner: FakeSession
    private let events: LockedBox<[String]>

    init(inner: FakeSession, events: LockedBox<[String]>) {
        self.inner = inner
        self.events = events
    }

    func snapshot() async -> SessionSnapshot { await inner.snapshot() }
    func hold(_ coordinate: Coordinate) async throws {
        events.withValue { $0.append("hold") }
        try await inner.hold(coordinate)
    }
    func start(_ timeline: Timeline, playbackRate: Double) async throws {
        events.withValue { $0.append("start") }
        try await inner.start(timeline, playbackRate: playbackRate)
    }
    func pause() async { await inner.pause() }
    func resume() async throws { try await inner.resume() }
    func confirmNextLeg() async throws { try await inner.confirmNextLeg() }
    func stopAndClear() async -> StopOutcome {
        events.withValue { $0.append("stop") }
        return await inner.stopAndClear()
    }
    func drivingSpliceAnchor(leadSeconds: Double) async throws -> DrivingSpliceAnchor {
        try await inner.drivingSpliceAnchor(leadSeconds: leadSeconds)
    }
    func replaceDrivingRemainder(anchor: DrivingSpliceAnchor, suffix: TimelineLeg) async throws {
        try await inner.replaceDrivingRemainder(anchor: anchor, suffix: suffix)
    }
}

@MainActor
final class RecoveryModelTests: XCTestCase {
    private func makeModel(session: any SessionControlling, store: FakeRecoveryMarkerPersisting, mode: ExecutionMode) -> LocationLabModel {
        LocationLabModel(
            dependencies: AppDependencies(
                importer: FakeImporter(), replay: FakeReplayCompiler(), driving: FakeDrivingCompiler(),
                routing: FakeRoutingProvider(), session: session
            ),
            executionMode: mode,
            recoveryStore: store
        )
    }

    private func enterCoordinate(_ model: LocationLabModel) {
        try! model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")
    }

    func testRecoveryMarkerWrittenBeforeDeviceStart() async {
        let events = LockedBox<[String]>([])
        let inner = FakeSession()
        let session = OrderedSession(inner: inner, events: events)
        let store = FakeRecoveryMarkerPersisting(eventLog: events)
        let model = makeModel(session: session, store: store, mode: .deviceEnabled)
        enterCoordinate(model)

        await model.startHold()

        XCTAssertEqual(events.withValue { $0 }, ["marker:true", "hold"])
        XCTAssertEqual(store.writes, [true])
        XCTAssertEqual(model.state.recoveryMarker, .required)
        XCTAssertFalse(model.state.recoveryRestoreRequired)
        let counts = await inner.invocationCounts()
        XCTAssertEqual(counts.hold, 1)
    }

    func testRecoveryMarkerWriteFailureBlocksDeviceStart() async {
        let events = LockedBox<[String]>([])
        let inner = FakeSession()
        let session = OrderedSession(inner: inner, events: events)
        let store = FakeRecoveryMarkerPersisting(eventLog: events)
        store.writeError = TestFixtureError.providerFailed
        let model = makeModel(session: session, store: store, mode: .deviceEnabled)
        enterCoordinate(model)

        await model.startHold()

        XCTAssertEqual(events.withValue { $0 }, [])
        XCTAssertEqual(store.writes, [])
        XCTAssertEqual(model.state.recoveryMarker, .writeFailed)
        XCTAssertTrue(model.state.recoveryRestoreRequired)
        XCTAssertNotNil(model.state.errorMessage)
        let counts = await inner.invocationCounts()
        XCTAssertEqual(counts.hold, 0)
    }

    func testPreviewStartDoesNotWriteRecoveryMarker() async {
        let inner = FakeSession()
        let store = FakeRecoveryMarkerPersisting()
        let model = makeModel(session: inner, store: store, mode: .preview)
        enterCoordinate(model)

        await model.startHold()

        XCTAssertEqual(store.writes, [])
        XCTAssertEqual(model.state.recoveryMarker, .absent)
        let counts = await inner.invocationCounts()
        XCTAssertEqual(counts.hold, 1)
    }

    func testPreviewCannotClearUnresolvedDeviceMarker() async {
        let inner = FakeSession()
        await inner.setStopOutcome(.previewStopped)
        let store = FakeRecoveryMarkerPersisting(initialValue: true)
        let model = makeModel(session: inner, store: store, mode: .preview)
        enterCoordinate(model)

        await model.startHold()
        await model.stop()

        XCTAssertEqual(store.writes, [])
        XCTAssertTrue(store.value)
        XCTAssertEqual(model.state.recoveryMarker, .required)
        XCTAssertTrue(model.state.recoveryRestoreRequired)
    }

    func testRelaunchUnknownRequiresExplicitRestoreThenSuccessfulClear() async {
        let inner = FakeSession()
        await inner.setStopOutcome(.serviceAcknowledged)
        let store = FakeRecoveryMarkerPersisting(initialValue: true)
        let model = makeModel(session: inner, store: store, mode: .deviceEnabled)
        enterCoordinate(model)

        await model.startHold()
        var counts = await inner.invocationCounts()
        XCTAssertEqual(counts.hold, 0)
        XCTAssertTrue(model.state.recoveryRestoreRequired)

        await model.stop()

        XCTAssertEqual(store.writes, [false])
        XCTAssertFalse(store.value)
        XCTAssertEqual(model.state.recoveryMarker, .absent)
        XCTAssertFalse(model.state.recoveryRestoreRequired)
        counts = await inner.invocationCounts()
        XCTAssertEqual(counts.stop, 1)
    }

    func testNotActiveAfterBackendClearResolvesPreviousProcessMarker() async {
        let inner = FakeSession()
        await inner.setStopOutcome(.notActive)
        let store = FakeRecoveryMarkerPersisting(initialValue: true)
        let model = makeModel(session: inner, store: store, mode: .deviceEnabled)

        await model.stop()

        XCTAssertEqual(store.writes, [false])
        XCTAssertFalse(store.value)
        XCTAssertEqual(model.state.recoveryMarker, .absent)
        XCTAssertFalse(model.state.recoveryRestoreRequired)
    }

    func testDuplicateStopAfterSuccessfulClearDoesNotRepeatBackendClear() async {
        let inner = FakeSession()
        await inner.setStopOutcome(.serviceAcknowledged)
        let store = FakeRecoveryMarkerPersisting(initialValue: true)
        let model = makeModel(session: inner, store: store, mode: .deviceEnabled)

        await model.stop()
        await model.stop()

        XCTAssertEqual(store.writes, [false])
        let counts = await inner.invocationCounts()
        XCTAssertEqual(counts.stop, 1)
    }

    func testClearFailureKeepsMarkerUnresolved() async {
        let inner = FakeSession()
        await inner.setStopOutcome(.unknown)
        let store = FakeRecoveryMarkerPersisting(initialValue: true)
        let model = makeModel(session: inner, store: store, mode: .deviceEnabled)

        await model.stop()

        XCTAssertEqual(store.writes, [])
        XCTAssertTrue(store.value)
        XCTAssertEqual(model.state.recoveryMarker, .required)
        XCTAssertTrue(model.state.recoveryRestoreRequired)
    }

    func testUnreadableMarkerFailsClosedForRealDevice() async {
        let inner = FakeSession()
        let store = FakeRecoveryMarkerPersisting()
        store.readError = TestFixtureError.providerFailed
        let model = makeModel(session: inner, store: store, mode: .deviceEnabled)
        enterCoordinate(model)

        await model.startHold()

        XCTAssertEqual(model.state.recoveryMarker, .unreadable)
        XCTAssertTrue(model.state.recoveryRestoreRequired)
        let counts = await inner.invocationCounts()
        XCTAssertEqual(counts.hold, 0)
    }

    func testInactiveAndForegroundTransitionsDoNotRecoverOrRevive() async {
        let inner = FakeSession()
        let store = FakeRecoveryMarkerPersisting(initialValue: true)
        let model = makeModel(session: inner, store: store, mode: .deviceEnabled)

        model.sceneDidBecomeInactive()
        await model.sceneDidBecomeActive()

        XCTAssertTrue(model.state.recoveryRestoreRequired)
        XCTAssertEqual(store.writes, [])
        let counts = await inner.invocationCounts()
        XCTAssertEqual(counts.hold, 0)
        XCTAssertEqual(counts.stop, 0)
    }
}
