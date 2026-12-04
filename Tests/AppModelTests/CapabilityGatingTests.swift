import XCTest
import LocationContracts
@testable import AppModel

private final class CapabilityRecoveryStore: RecoveryMarkerPersisting {
    func isRecoveryRequired() throws -> Bool { false }
    func setRecoveryRequired(_ required: Bool) throws {}
}

@MainActor
final class CapabilityGatingTests: XCTestCase {
    private func makeModel(session: FakeSession, routing: FakeRoutingProvider, mode: ExecutionMode, includeRecoveryStore: Bool = false) -> LocationLabModel {
        LocationLabModel(
            dependencies: AppDependencies(
                importer: FakeImporter(), replay: FakeReplayCompiler(), driving: FakeDrivingCompiler(),
                routing: routing, session: session
            ),
            executionMode: mode,
            recoveryStore: includeRecoveryStore ? CapabilityRecoveryStore() : nil
        )
    }

    func testValidationModeWithoutOperatorConsentMakesNoDeviceCall() async {
        let session = FakeSession()
        let model = makeModel(session: session, routing: FakeRoutingProvider(), mode: .deviceValidation(consented: false))
        try! model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")

        await model.startHold()

        XCTAssertEqual(model.state.errorMessage, AppErrorPresentation.operatorConsentRequired)
        XCTAssertFalse(model.state.canRequestNewSession)
        XCTAssertFalse(model.state.claimsRealDevice)
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.hold, 0)
    }

    func testValidationModeWithExplicitOperatorConsentUsesOnlyValidationComposition() async {
        let session = FakeSession()
        let model = makeModel(session: session, routing: FakeRoutingProvider(), mode: .deviceValidation(consented: true), includeRecoveryStore: true)
        try! model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")

        await model.startHold()

        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.hold, 1)
        XCTAssertEqual(model.state.activeSessionKind, .hold)
    }

    func testOpeningModelDoesNotPrepareDeviceOrRequestRoute() async {
        let session = FakeSession()
        let routing = FakeRoutingProvider()
        _ = makeModel(session: session, routing: routing, mode: .deviceValidation(consented: true))

        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.hold, 0)
        XCTAssertEqual(counts.start, 0)
        let requestCount = await routing.requestCount()
        XCTAssertEqual(requestCount, 0)
    }

    func testLossOfCapabilityDuringActiveSessionSurfacesUnknownAndBlocksNewStart() async {
        let session = FakeSession()
        let model = makeModel(session: session, routing: FakeRoutingProvider(), mode: .deviceEnabled, includeRecoveryStore: true)
        try! model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")
        await model.startHold()
        await session.setSnapshot(SessionSnapshot(phase: .unknown, generation: 1, isPreviewOnly: false, stopOutcome: .unknown, message: "Connection lost"))

        await model.refreshSnapshot()

        XCTAssertTrue(model.state.hasUnresolvedUnknownStop)
        XCTAssertEqual(model.state.session.phase, .unknown)
        XCTAssertNotEqual(model.state.clearOutcomeMessage, AppErrorPresentation.stopOutcomeMessage(.serviceAcknowledged))
        await model.startHold()
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.hold, 1)
    }
}
