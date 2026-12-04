import LocationContracts

/// Explicit in-memory preview backend. It performs no OS, network, or device-service operation.
public actor PreviewBackend: LocationBackend {
    private var prepared = false
    private var currentPreviewCoordinate: Coordinate?

    public init() {}

    public func prepare() async throws -> BackendCapabilities {
        prepared = true
        return BackendCapabilities(canSetCoordinate: true, isPreviewOnly: true)
    }

    public func setCoordinate(_ coordinate: Coordinate, sequence: UInt64) async throws -> EmissionReceipt {
        guard prepared else { throw ContractError.disconnected }
        currentPreviewCoordinate = coordinate
        return EmissionReceipt(sequence: sequence, serviceAcknowledged: false)
    }

    public func clear() async throws -> StopOutcome {
        guard prepared else { return .notActive }
        prepared = false
        currentPreviewCoordinate = nil
        return .previewStopped
    }

    public func disconnect() async {}

    public func previewCoordinate() -> Coordinate? {
        currentPreviewCoordinate
    }
}
