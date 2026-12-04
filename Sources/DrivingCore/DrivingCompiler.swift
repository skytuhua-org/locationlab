import LocationContracts

public struct DrivingCompiler: DrivingCompiling {
    public init() {}

    public func compile(route: RoutePlan, profile: VehicleProfile) throws -> DrivingResult {
        let geometry = try RouteValidator.validate(route)
        let plan = try SpeedPlanner.plan(route: route, profile: profile)
        let leg = try DrivingTimelineBuilder.build(plan: plan, geometry: geometry)
        var warnings = plan.warnings
        if let eta = route.estimatedDurationSeconds, eta > 0 {
            let difference = abs(leg.durationSeconds - eta)
            if difference > max(10, eta * 0.10) {
                warnings.append(DrivingWarning.durationDiffersFromProviderETA)
            }
        }
        let timeline = try Timeline(source: .generatedDriving, legs: [leg])
        return DrivingResult(timeline: timeline, warnings: warnings)
    }

    public func compileRemaining(route: RoutePlan, profile: VehicleProfile, anchor: PlaybackFrame) throws -> TimelineLeg {
        let geometry = try RouteValidator.validate(route)
        let plan = try SpeedPlanner.planRemaining(route: route, profile: profile, anchor: anchor)
        return try DrivingTimelineBuilder.build(plan: plan, geometry: geometry)
    }
}

public struct UnavailableRoutingProvider: RoutingProvider {
    public init() {}
    public func route(_ request: RouteRequest) async throws -> RoutePlan { throw ContractError.notAuthorized }
}
