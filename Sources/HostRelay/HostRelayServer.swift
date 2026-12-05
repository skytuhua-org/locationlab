import Foundation
@preconcurrency import Network
import LocationContracts

/// Token-authenticated newline-delimited JSON TCP relay for an operator-controlled host.
/// It exposes the host's authoritative SessionControlling instance without embedding transport
/// credentials or native device access in the iOS app process.
public final class HostRelayServer: @unchecked Sendable {
    private let session: any SessionControlling
    private let token: String
    private let requestedPort: UInt16
    private let allowLAN: Bool
    private let advertiseBonjour: Bool
    private let registry = ConnectionRegistry()

    private actor ConnectionRegistry {
        private var listener: NWListener?
        private var activeConnections: [ObjectIdentifier: NWConnection] = [:]

        func setListener(_ listener: NWListener) { self.listener = listener }
        func add(_ connection: NWConnection) { activeConnections[ObjectIdentifier(connection)] = connection }
        func remove(_ connection: NWConnection) { activeConnections.removeValue(forKey: ObjectIdentifier(connection)) }
        func takeAll() -> (NWListener?, [NWConnection]) {
            defer {
                listener = nil
                activeConnections.removeAll()
            }
            return (listener, Array(activeConnections.values))
        }
    }

    public init(
        session: any SessionControlling,
        token: String,
        port: UInt16 = 0,
        allowLAN: Bool = false,
        advertiseBonjour: Bool = false
    ) {
        self.session = session
        self.token = token
        self.requestedPort = port
        self.allowLAN = allowLAN
        self.advertiseBonjour = advertiseBonjour
    }

    public func start() async throws -> UInt16 {
        guard !token.isEmpty else { throw ContractError.invalidInput }
        let parameters = NWParameters.tcp
        parameters.acceptLocalOnly = !allowLAN
        let endpointPort: NWEndpoint.Port
        if requestedPort == 0 {
            endpointPort = .any
        } else if let parsed = NWEndpoint.Port(rawValue: requestedPort) {
            endpointPort = parsed
        } else {
            throw ContractError.invalidInput
        }
        let listener = try NWListener(using: parameters, on: endpointPort)
        if advertiseBonjour {
            listener.service = NWListener.Service(name: "LocationLab", type: "_locationlab._tcp")
        }
        listener.newConnectionLimit = 8
        listener.newConnectionHandler = { [weak self] connection in
            guard let self else { connection.cancel(); return }
            Task {
                await self.registry.add(connection)
                await self.handle(connection: connection)
                await self.registry.remove(connection)
            }
        }
        try await listener.startAndWait()
        await registry.setListener(listener)
        guard let port = listener.port?.rawValue, port != 0 else { throw ContractError.unavailable }
        return port
    }

    public func cancel() async {
        let (currentListener, connections) = await registry.takeAll()
        currentListener?.cancel()
        for connection in connections { connection.cancel() }
    }

    private func handle(connection: NWConnection) async {
        do {
            try await connection.startAndWait()
            var buffer = Data()
            while !Task.isCancelled {
                let chunk = try await connection.receiveChunk()
                let newlineOffset = chunk.firstIndex(of: 0x0a)
                if let newlineOffset {
                    guard newlineOffset == chunk.index(before: chunk.endIndex) else {
                        throw ContractError.invalidResponse
                    }
                }
                buffer.append(chunk)
                guard buffer.count <= HostRelayWire.maximumFrameBytes else {
                    throw ContractError.invalidResponse
                }
                if newlineOffset != nil {
                    buffer.removeLast()
                    let line = buffer
                    buffer.removeAll()
                    if !line.isEmpty {
                        let response = await responseData(for: line)
                        try await connection.sendData(response)
                    }
                }
            }
        } catch {
            // A client disconnect or malformed stream closes only that client connection.
        }
        connection.cancel()
    }

    private func responseData(for line: Data) async -> Data {
        let response: HostRelayResponse
        do {
            let request = try HostRelayWire.decodeAuthenticated(HostRelayRequest.self, line: line, token: token)
            guard HostRelayWire.tokensEqual(request.token, token) else {
                response = HostRelayResponse(id: request.id, ok: false, errorKind: .notAuthorized)
                return (try? HostRelayWire.encodeAuthenticated(response, token: token)) ?? Data()
            }
            response = await execute(request)
        } catch {
            response = HostRelayResponse(id: 0, ok: false, errorKind: .notAuthorized)
            return (try? HostRelayWire.encode(response)) ?? Data()
        }
        return (try? HostRelayWire.encodeAuthenticated(response, token: token)) ?? Data()
    }

    private func execute(_ request: HostRelayRequest) async -> HostRelayResponse {
        var response = HostRelayResponse(id: request.id, ok: false)
        do {
            switch request.method {
            case .snapshot:
                response.snapshot = SessionSnapshotDTO(await session.snapshot())
            case .hold:
                guard let coordinate = try request.coordinate?.value() else { throw ContractError.invalidInput }
                try await session.hold(coordinate)
            case .start:
                guard let timeline = try request.timeline?.value(), let rate = request.playbackRate else {
                    throw ContractError.invalidInput
                }
                try await session.start(timeline, playbackRate: rate)
            case .pause:
                await session.pause()
            case .resume:
                try await session.resume()
            case .confirmNextLeg:
                try await session.confirmNextLeg()
            case .stopAndClear:
                response.stopOutcome = await session.stopAndClear().rawValue
            case .drivingSpliceAnchor:
                guard let lead = request.leadSeconds else { throw ContractError.invalidInput }
                response.anchor = DrivingSpliceAnchorDTO(try await session.drivingSpliceAnchor(leadSeconds: lead))
            case .replaceDrivingRemainder:
                guard let anchor = try request.anchor?.value(), let suffix = try request.suffix?.value() else {
                    throw ContractError.invalidInput
                }
                try await session.replaceDrivingRemainder(anchor: anchor, suffix: suffix)
            }
            response.ok = true
        } catch {
            response.ok = false
            response.errorKind = HostRelayWire.errorKind(for: error)
        }
        return response
    }
}
