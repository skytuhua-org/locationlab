import Foundation
@preconcurrency import Network
import LocationContracts

/// Authenticated client for the operator-controlled macOS host relay.
/// The actor serializes protocol operations, preserving the relay's request/response ordering.
public actor HostRelayClient: SessionControlling {
    public static let unavailableSnapshotMessage = "Host relay unavailable"

    private var host: String
    private var port: UInt16
    private var token: String
    private var endpoint: NWEndpoint?
    private var connection: NWConnection?
    private var nextRequestID: UInt64 = 0
    private var performInFlight = false
    private var performWaiters: [CheckedContinuation<Void, Never>] = []

    public init(host: String, port: UInt16, token: String) {
        self.host = host
        self.port = port
        self.token = token
        self.endpoint = nil
    }

    public init(endpoint: NWEndpoint, token: String) {
        self.host = ""
        self.port = 0
        self.token = token
        self.endpoint = endpoint
    }

    public func updateConfiguration(host: String, port: UInt16, token: String) {
        self.host = host
        self.port = port
        self.token = token
        self.endpoint = nil
        resetConnection()
    }

    public func updateConfiguration(endpoint: NWEndpoint, token: String) {
        self.host = ""
        self.port = 0
        self.token = token
        self.endpoint = endpoint
        resetConnection()
    }

    public func disconnect() {
        resetConnection()
    }

    /// Throws instead of masking transport failure; used only for explicit operator connection validation.
    public func validateConnection() async throws -> SessionSnapshot {
        let response = try await perform(HostRelayRequest(method: .snapshot))
        guard let snapshot = response.snapshot else { throw ContractError.invalidResponse }
        return try snapshot.value()
    }

    public func snapshot() async -> SessionSnapshot {
        do {
            let response = try await perform(HostRelayRequest(method: .snapshot))
            guard let snapshot = response.snapshot else { throw ContractError.invalidResponse }
            return try snapshot.value()
        } catch {
            return SessionSnapshot(
                phase: .unknown,
                isPreviewOnly: false,
                message: Self.unavailableSnapshotMessage
            )
        }
    }

    public func hold(_ coordinate: Coordinate) async throws {
        var request = HostRelayRequest(method: .hold)
        request.coordinate = CoordinateDTO(coordinate)
        _ = try await perform(request)
    }

    public func start(_ timeline: Timeline, playbackRate: Double) async throws {
        var request = HostRelayRequest(method: .start)
        request.timeline = TimelineDTO(timeline)
        request.playbackRate = playbackRate
        _ = try await perform(request)
    }

    public func pause() async {
        _ = try? await perform(HostRelayRequest(method: .pause))
    }

    public func resume() async throws {
        _ = try await perform(HostRelayRequest(method: .resume))
    }

    public func confirmNextLeg() async throws {
        _ = try await perform(HostRelayRequest(method: .confirmNextLeg))
    }

    public func stopAndClear() async -> StopOutcome {
        do {
            let response = try await perform(HostRelayRequest(method: .stopAndClear))
            guard let raw = response.stopOutcome, let outcome = StopOutcome(rawValue: raw) else { return .unknown }
            return outcome
        } catch {
            return .unknown
        }
    }

    public func drivingSpliceAnchor(leadSeconds: Double) async throws -> DrivingSpliceAnchor {
        var request = HostRelayRequest(method: .drivingSpliceAnchor)
        request.leadSeconds = leadSeconds
        let response = try await perform(request)
        guard let anchor = response.anchor else { throw ContractError.invalidResponse }
        return try anchor.value()
    }

    public func replaceDrivingRemainder(anchor: DrivingSpliceAnchor, suffix: TimelineLeg) async throws {
        var request = HostRelayRequest(method: .replaceDrivingRemainder)
        request.anchor = DrivingSpliceAnchorDTO(anchor)
        request.suffix = TimelineLegDTO(suffix)
        _ = try await perform(request)
    }

    private func perform(_ template: HostRelayRequest) async throws -> HostRelayResponse {
        await acquirePerformTurn()
        defer { releasePerformTurn() }
        let hasConfiguredEndpoint = endpoint != nil
            || (!host.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && port != 0)
        guard hasConfiguredEndpoint, !token.isEmpty else { throw ContractError.unavailable }
        nextRequestID &+= 1
        var request = template
        request.id = nextRequestID
        request.token = token
        let connection = try await ensureConnection()
        let outboundRequest = request
        let authToken = token
        do {
            try await connection.sendData(HostRelayWire.encodeAuthenticated(outboundRequest, token: authToken), timeoutSeconds: 10)
            let line = try await receiveLine(connection, timeoutSeconds: 15)
            let response: HostRelayResponse
            if let authenticated = try? HostRelayWire.decodeAuthenticated(HostRelayResponse.self, line: line, token: token) {
                response = authenticated
            } else {
                // Only unauthenticated plaintext rejection is accepted; it can deny service but cannot issue control.
                let plaintext = try HostRelayWire.decode(HostRelayResponse.self, line: line)
                guard !plaintext.ok else { throw ContractError.invalidResponse }
                response = plaintext
            }
            guard response.ok else {
                throw HostRelayWire.error(for: response.errorKind ?? .operationFailed)
            }
            guard response.id == request.id else { throw ContractError.invalidResponse }
            return response
        } catch {
            resetConnection()
            throw error
        }
    }

    private func acquirePerformTurn() async {
        guard performInFlight else {
            performInFlight = true
            return
        }
        await withCheckedContinuation { continuation in
            performWaiters.append(continuation)
        }
    }

    private func releasePerformTurn() {
        guard !performWaiters.isEmpty else {
            performInFlight = false
            return
        }
        let next = performWaiters.removeFirst()
        next.resume()
    }

    private func ensureConnection() async throws -> NWConnection {
        if let connection { return connection }
        let connection: NWConnection
        if let endpoint {
            connection = NWConnection(to: endpoint, using: HostRelayNetworkParameters.tcp())
        } else {
            guard let endpointPort = NWEndpoint.Port(rawValue: port) else { throw ContractError.invalidInput }
            connection = NWConnection(
                host: NWEndpoint.Host(host),
                port: endpointPort,
                using: HostRelayNetworkParameters.tcp()
            )
        }
        try await connection.startAndWait(timeoutSeconds: 3)
        self.connection = connection
        return connection
    }

    private func receiveLine(_ connection: NWConnection, timeoutSeconds: TimeInterval) async throws -> Data {
        var buffer = Data()
        while true {
            let chunk = try await connection.receiveChunk(timeoutSeconds: timeoutSeconds)
            if let newline = chunk.firstIndex(of: 0x0a) {
                guard newline == chunk.index(before: chunk.endIndex) else { throw ContractError.invalidResponse }
                buffer.append(chunk)
                buffer.removeLast()
                return buffer
            }
            buffer.append(chunk)
            guard buffer.count <= HostRelayWire.maximumFrameBytes else { throw ContractError.invalidResponse }
        }
    }

    private func resetConnection() {
        connection?.cancel()
        connection = nil
    }
}
