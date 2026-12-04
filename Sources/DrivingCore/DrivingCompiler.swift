import LocationContracts

/// Starter only. Agent 02 owns implementation.
public struct DrivingCompiler: DrivingCompiling {
    public init() {}
    public func compile(route: RoutePlan, profile: VehicleProfile) throws -> DrivingResult { throw ContractError.notImplemented }
    public func compileRemaining(route: RoutePlan, profile: VehicleProfile, anchor: PlaybackFrame) throws -> TimelineLeg { throw ContractError.notImplemented }
}
public struct UnavailableRoutingProvider: RoutingProvider {
    public init() {}
    public func route(_ request: RouteRequest) async throws -> RoutePlan { throw ContractError.notAuthorized }
}
