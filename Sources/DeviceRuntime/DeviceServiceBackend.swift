import Foundation
import LocationContracts

public struct DeviceTransportPreparation: Equatable, Sendable {
    public let authorizedDevice: Bool
    public let locationServiceAvailable: Bool
    public init(authorizedDevice: Bool, locationServiceAvailable: Bool) {
        self.authorizedDevice = authorizedDevice
        self.locationServiceAvailable = locationServiceAvailable
    }
}

public struct DeviceTransportAcknowledgement: Equatable, Sendable {
    public let acknowledged: Bool
    public init(acknowledged: Bool) { self.acknowledged = acknowledged }
}

/// Reviewed boundary for an authorized development-device transport. Implementations
/// must enforce their own I/O progress or cooperate with cancellation; completion alone
/// is represented as acknowledged=false unless the transport has real service proof.
public protocol DeveloperTransport: Sendable {
    func prepare() async throws -> DeviceTransportPreparation
    func setCoordinate(_ coordinate: Coordinate, operationID: UInt64) async throws -> DeviceTransportAcknowledgement
    func clear() async throws -> DeviceTransportAcknowledgement
    func close() async
}

public protocol TransientRecoveryBackend: Sendable {
    func resetForTransientRecovery() async throws
}

/// Bounded device-service adapter. It never fabricates acknowledgements and quarantines
/// a channel after an uncertain timeout or close during an in-flight operation instead of
/// reusing it behind work whose service-side effect is unknown.
public actor DeviceServiceBackend: LocationBackend, BackendHealthReporting, TransientRecoveryBackend {
    private let transport: any DeveloperTransport
    private let clock: any MonotonicClock
    private var prepared = false
    private var closed = false
    private var closing = false
    private var closeEpoch: UInt64 = 0
    private var quarantined = false
    private var operationID: UInt64 = 0
    private var operationInProgress = false
    private var operationWaiters: [CheckedContinuation<Void, Never>] = []

    public init(transport: any DeveloperTransport, clock: any MonotonicClock) {
        self.transport = transport
        self.clock = clock
    }

    public func prepare() async throws -> BackendCapabilities {
        try await acquireOperation()
        defer { releaseOperation() }
        let epoch = closeEpoch
        prepared = false
        do {
            let preparation = try await bounded(timeoutNanoseconds: 15_000_000_000) {
                try await self.transport.prepare()
            }
            guard epoch == closeEpoch, !closing, !Task.isCancelled else {
                throw ContractError.disconnected
            }
            guard preparation.authorizedDevice, preparation.locationServiceAvailable else {
                throw RuntimeError.backendUnavailable
            }
            prepared = true
            closed = false
            return BackendCapabilities(canSetCoordinate: true, isPreviewOnly: false)
        } catch {
            throw mapped(error)
        }
    }

    public func setCoordinate(_ coordinate: Coordinate, sequence: UInt64) async throws -> EmissionReceipt {
        try await acquireOperation()
        defer { releaseOperation() }
        guard prepared, !closed else { throw ContractError.disconnected }
        let epoch = closeEpoch
        guard operationID < UInt64.max else {
            quarantined = true
            throw RuntimeError.sequenceOverflow
        }
        operationID += 1
        let transportOperationID = operationID
        do {
            let acknowledgement = try await bounded(timeoutNanoseconds: 3_000_000_000) {
                try await self.transport.setCoordinate(coordinate, operationID: transportOperationID)
            }
            guard epoch == closeEpoch, !closing else { throw ContractError.disconnected }
            return EmissionReceipt(sequence: sequence, serviceAcknowledged: acknowledgement.acknowledged)
        } catch {
            throw mapped(error)
        }
    }

    public func clear() async throws -> StopOutcome {
        try await acquireOperation()
        defer { releaseOperation() }
        guard prepared, !closed else { return .notActive }
        let epoch = closeEpoch
        do {
            let acknowledgement = try await bounded(timeoutNanoseconds: 3_000_000_000) {
                try await self.transport.clear()
            }
            guard epoch == closeEpoch, !closing else { return .unknown }
            if acknowledgement.acknowledged {
                prepared = false
                return .serviceAcknowledged
            }
            quarantined = true
            return .unknown
        } catch {
            _ = mapped(error)
            return .unknown
        }
    }

    public func disconnect() async {
        guard !closed, !closing else { return }
        if operationInProgress { quarantined = true }
        closing = true
        closeEpoch &+= 1
        closed = true
        prepared = false
        defer { closing = false }
        do {
            try await bounded(timeoutNanoseconds: 2_000_000_000) {
                await self.transport.close()
            }
        } catch {
            quarantined = true
        }
    }

    public func resetForTransientRecovery() async throws {
        guard !closing, !operationInProgress else { throw RuntimeError.operationInProgress }
        closing = true
        closeEpoch &+= 1
        prepared = false
        closed = true
        defer { closing = false }
        do {
            try await bounded(timeoutNanoseconds: 2_000_000_000) {
                await self.transport.close()
            }
            closed = false
            quarantined = false
        } catch {
            quarantined = true
            throw mapped(error)
        }
    }

    public func healthEvents() async -> AsyncStream<BackendHealthEvent> {
        guard let reporting = transport as? any BackendHealthReporting else {
            return AsyncStream { continuation in continuation.finish() }
        }
        return await reporting.healthEvents()
    }

    private func bounded<Success: Sendable>(
        timeoutNanoseconds: UInt64,
        operation: @escaping @Sendable () async throws -> Success
    ) async throws -> Success {
        try await boundedOperation(clock: clock, timeoutNanoseconds: timeoutNanoseconds, operation: operation)
    }

    private func mapped(_ error: Error) -> Error {
        if error is ContractError, (error as? ContractError) == .timedOut {
            quarantined = true
            return ContractError.timedOut
        }
        if error is CancellationError {
            quarantined = true
            return ContractError.timedOut
        }
        if let contractError = error as? ContractError { return contractError }
        if let runtimeError = error as? RuntimeError { return runtimeError }
        return RuntimeError.backendUnavailable
    }

    private func acquireOperation() async throws {
        guard !quarantined, !closing else { throw RuntimeError.backendUnavailable }
        try Task.checkCancellation()
        guard operationWaiters.count < 16 else { throw RuntimeError.operationInProgress }
        if !operationInProgress {
            operationInProgress = true
            return
        }
        await withCheckedContinuation { continuation in
            operationWaiters.append(continuation)
        }
        // A queued caller may have been cancelled or the channel quarantined
        // while the previous operation was suspended. Transfer the lease onward.
        guard !quarantined, !closing, !Task.isCancelled else {
            releaseOperation()
            if Task.isCancelled { throw CancellationError() }
            throw RuntimeError.backendUnavailable
        }
    }

    private func releaseOperation() {
        if operationWaiters.isEmpty {
            operationInProgress = false
        } else {
            operationWaiters.removeFirst().resume()
        }
    }
}

public protocol PairingStore: Sendable {
    func load(deviceID: String) async throws -> Data?
    func replace(data: Data, deviceID: String) async throws
    func delete(deviceID: String) async throws
}

/// Validating in-memory pairing store for non-native tests. Platform-protected storage
/// remains blocked until the native credential format and operator authorization are validated.
public actor InMemoryPairingStore: PairingStore {
    private var values: [String: Data] = [:]
    public init() {}

    public func load(deviceID: String) async throws -> Data? {
        try validate(deviceID: deviceID)
        return values[deviceID]
    }

    public func replace(data: Data, deviceID: String) async throws {
        try validate(deviceID: deviceID)
        guard !data.isEmpty, data.count <= 65_536 else { throw RuntimeError.invalidPairingRecord }
        values[deviceID] = data
    }

    public func delete(deviceID: String) async throws {
        try validate(deviceID: deviceID)
        values.removeValue(forKey: deviceID)
    }

    private func validate(deviceID: String) throws {
        let valid = (8...128).contains(deviceID.count) && deviceID.allSatisfy { character in
            character.isHexDigit
        }
        guard valid else { throw RuntimeError.invalidPairingRecord }
    }
}
