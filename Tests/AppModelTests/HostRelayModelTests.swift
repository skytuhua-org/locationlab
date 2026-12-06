import XCTest
import LocationContracts
import HostRelay
@testable import AppModel

@MainActor
final class HostRelayModelTests: XCTestCase {
    private func makeSwitchableModel(port: UInt16, token: String) -> (LocationLabModel, SwitchableSessionController, FakeSession) {
        let preview = FakeSession()
        let relayClient = HostRelayClient(host: "127.0.0.1", port: port, token: token)
        let switchable = SwitchableSessionController(previewController: preview, relayClient: relayClient)
        let model = LocationLabModel(
            dependencies: AppDependencies(
                importer: FakeImporter(),
                replay: FakeReplayCompiler(),
                driving: FakeDrivingCompiler(),
                routing: FakeRoutingProvider(),
                session: switchable
            )
        )
        return (model, switchable, preview)
    }

    func testConnectRoutesOperationsThroughRelayAndDisconnectStopsBeforePreview() async throws {
        let hostSession = FakeSession()
        let token = "test-token-1234567890"
        let server = HostRelayServer(session: hostSession, token: token, port: 0)
        let port = try await server.start()
        defer { Task { await server.cancel() } }
        let (model, _, _) = makeSwitchableModel(port: port, token: token)

        let connected = await model.connectHostRelay(host: "127.0.0.1", portText: String(port), token: token)
        XCTAssertTrue(connected)
        XCTAssertTrue(model.state.hostRelayConnected)

        try model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")
        await model.startHold()
        let hostCounts = await hostSession.invocationCounts()
        XCTAssertEqual(hostCounts.hold, 1)
        XCTAssertEqual(model.state.activeSessionKind, .hold)

        let disconnected = await model.disconnectHostRelay()
        XCTAssertTrue(disconnected)
        XCTAssertFalse(model.state.hostRelayConnected)
        let finalCounts = await hostSession.invocationCounts()
        XCTAssertEqual(finalCounts.stop, 1)
    }


    func testSameEndpointReconnectIsAllowedWhileSessionStateIsActive() async throws {
        let token = "reconnect-token-123456"
        let firstServer = HostRelayServer(session: FakeSession(), token: token, port: 0)
        let port = try await firstServer.start()
        let (model, _, _) = makeSwitchableModel(port: port, token: token)
        let initiallyConnected = await model.connectHostRelay(host: "127.0.0.1", portText: String(port), token: token)
        XCTAssertTrue(initiallyConnected)
        try model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")
        await model.startHold()
        XCTAssertEqual(model.state.activeSessionKind, .hold)
        await firstServer.cancel()

        let connectedWhileDown = await model.connectHostRelay(host: "127.0.0.1", portText: String(port), token: token)
        XCTAssertFalse(connectedWhileDown)
        XCTAssertEqual(model.state.activeSessionKind, .hold)

        let replacementServer = HostRelayServer(session: FakeSession(), token: token, port: port)
        _ = try await replacementServer.start()
        defer { Task { await replacementServer.cancel() } }
        let reconnected = await model.connectHostRelay(host: "127.0.0.1", portText: String(port), token: token)
        XCTAssertTrue(reconnected)
        XCTAssertTrue(model.state.hostRelayConnected)
    }

    func testWrongTokenDoesNotReachHostSession() async throws {
        let hostSession = FakeSession()
        let server = HostRelayServer(session: hostSession, token: "correct-token-123456", port: 0)
        let port = try await server.start()
        defer { Task { await server.cancel() } }
        let (model, _, _) = makeSwitchableModel(port: port, token: "wrong-token-123456")

        let connected = await model.connectHostRelay(host: "127.0.0.1", portText: String(port), token: "wrong-token-123456")
        XCTAssertFalse(connected)
        XCTAssertFalse(model.state.hostRelayConnected)
        XCTAssertNotNil(model.state.errorMessage)
        let counts = await hostSession.invocationCounts()
        XCTAssertEqual(counts.hold + counts.start, 0)
    }

    func testUnavailableSnapshotPreservesSessionUntilRelayReturns() async throws {
        let token = "test-token-1234567890"
        let hostSession = FakeSession()
        let initialServer = HostRelayServer(session: hostSession, token: token, port: 0)
        let port = try await initialServer.start()
        let (model, _, _) = makeSwitchableModel(port: port, token: token)
        defer { Task { await initialServer.cancel() } }

        let connected = await model.connectHostRelay(
            host: "127.0.0.1",
            portText: String(port),
            token: token,
            reportConnectionFeedback: false
        )
        XCTAssertTrue(connected)
        try model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")
        await model.startHold()
        let priorSession = model.state.session
        XCTAssertEqual(priorSession.phase, .holding)
        XCTAssertTrue(model.state.hostRelayReachable)

        await initialServer.cancel()
        await model.refreshSnapshot()
        XCTAssertEqual(model.state.session, priorSession)
        XCTAssertFalse(model.state.hostRelayReachable)
        XCTAssertFalse(model.state.recoveryRestoreRequired)

        let replacementServer = HostRelayServer(session: hostSession, token: token, port: port)
        _ = try await replacementServer.start()
        defer { Task { await replacementServer.cancel() } }
        await model.refreshSnapshot()
        XCTAssertTrue(model.state.hostRelayReachable)
        XCTAssertEqual(model.state.session, priorSession)
        XCTAssertFalse(model.state.recoveryRestoreRequired)
    }
}
