import LocationContracts

/// Starter only. Agent 03 owns implementation; no actual injection exists yet.
public actor SessionRunner: SessionControlling {
    public init(clock: any MonotonicClock, backend: any LocationBackend) {}
    public func snapshot() async -> SessionSnapshot { SessionSnapshot(message: "Runtime not implemented") }
    public func hold(_ coordinate: Coordinate) async throws { throw ContractError.notImplemented }
    public func start(_ timeline: Timeline, playbackRate: Double) async throws { throw ContractError.notImplemented }
    public func pause() async {}
    public func resume() async throws { throw ContractError.notImplemented }
    public func confirmNextLeg() async throws { throw ContractError.notImplemented }
    public func stopAndClear() async -> StopOutcome { .notActive }
    public func drivingSpliceAnchor(leadSeconds: Double) async throws -> DrivingSpliceAnchor { throw ContractError.notImplemented }
    public func replaceDrivingRemainder(anchor: DrivingSpliceAnchor, suffix: TimelineLeg) async throws { throw ContractError.notImplemented }
}
public struct UnavailableBackend: LocationBackend {
    public init() {}
    public func prepare() async throws -> BackendCapabilities { throw ContractError.unavailable }
    public func setCoordinate(_ coordinate: Coordinate, sequence: UInt64) async throws -> EmissionReceipt { throw ContractError.unavailable }
    public func clear() async throws -> StopOutcome { .unknown }
    public func disconnect() async {}
}
