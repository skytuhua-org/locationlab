import Foundation
import LocationContracts
import HostRelay

/// Composition-owned switch between the in-memory preview and an explicitly configured host relay.
/// Preview remains the default; the relay is active only after a validated operator connection.
public actor SwitchableSessionController: SessionControlling {
    private let previewController: any SessionControlling
    private var relayClient: HostRelayClient
    private var relayActive = false

    public init(previewController: any SessionControlling, relayClient: HostRelayClient) {
        self.previewController = previewController
        self.relayClient = relayClient
    }

    @discardableResult
    public func connectRelay(host: String, port: UInt16, token: String) async throws -> SessionSnapshot {
        relayActive = false
        await relayClient.updateConfiguration(host: host, port: port, token: token)
        let snapshot = try await relayClient.validateConnection()
        relayActive = true
        return snapshot
    }

    @discardableResult
    public func connectRelay(client: HostRelayClient) async throws -> SessionSnapshot {
        relayActive = false
        relayClient = client
        let snapshot = try await relayClient.validateConnection()
        relayActive = true
        return snapshot
    }

    public func usePreview() async {
        relayActive = false
        await relayClient.disconnect()
    }

    public func relayIsActive() -> Bool {
        relayActive
    }

    private var activeController: any SessionControlling {
        relayActive ? relayClient : previewController
    }

    public func snapshot() async -> SessionSnapshot {
        await activeController.snapshot()
    }

    public func hold(_ coordinate: Coordinate) async throws {
        try await activeController.hold(coordinate)
    }

    public func start(_ timeline: Timeline, playbackRate: Double) async throws {
        try await activeController.start(timeline, playbackRate: playbackRate)
    }

    public func pause() async {
        await activeController.pause()
    }

    public func resume() async throws {
        try await activeController.resume()
    }

    public func confirmNextLeg() async throws {
        try await activeController.confirmNextLeg()
    }

    public func stopAndClear() async -> StopOutcome {
        await activeController.stopAndClear()
    }

    public func drivingSpliceAnchor(leadSeconds: Double) async throws -> DrivingSpliceAnchor {
        try await activeController.drivingSpliceAnchor(leadSeconds: leadSeconds)
    }

    public func replaceDrivingRemainder(anchor: DrivingSpliceAnchor, suffix: TimelineLeg) async throws {
        try await activeController.replaceDrivingRemainder(anchor: anchor, suffix: suffix)
    }
}
