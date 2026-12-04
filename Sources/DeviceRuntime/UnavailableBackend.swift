import LocationContracts

/// Fail-closed production backend used until an authorized device transport is validated.
public struct UnavailableBackend: LocationBackend {
    public init() {}

    public func prepare() async throws -> BackendCapabilities {
        throw ContractError.unavailable
    }

    public func setCoordinate(_ coordinate: Coordinate, sequence: UInt64) async throws -> EmissionReceipt {
        throw ContractError.unavailable
    }

    public func clear() async throws -> StopOutcome {
        .unknown
    }

    public func disconnect() async {}
}
