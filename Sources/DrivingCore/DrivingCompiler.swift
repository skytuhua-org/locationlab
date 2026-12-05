import Foundation
import LocationContracts

/// Controls realistic dynamic speed variation, junction slowdowns, random red-light stops,
/// rounded corner trajectories, and subtle natural GPS lateral wander.
public struct DynamicTrafficOptions: Equatable, Sendable {
    public var junctionSlowdownEnabled: Bool
    public var redLightStopProbability: Double
    public var redLightMinSeconds: Double
    public var redLightMaxSeconds: Double
    public var straightBoostFactor: Double
    public var cornerRoundingMeters: Double
    public var gpsDriftMeters: Double
    public var randomSeed: UInt64

    public init(
        junctionSlowdownEnabled: Bool = true,
        redLightStopProbability: Double = 0.45,
        redLightMinSeconds: Double = 6,
        redLightMaxSeconds: Double = 18,
        straightBoostFactor: Double = 1.15,
        cornerRoundingMeters: Double = 12.0,
        gpsDriftMeters: Double = 2.2,
        randomSeed: UInt64 = UInt64.random(in: 1...UInt64.max)
    ) {
        self.junctionSlowdownEnabled = junctionSlowdownEnabled
        self.redLightStopProbability = min(max(redLightStopProbability, 0), 1)
        self.redLightMinSeconds = max(1, redLightMinSeconds)
        self.redLightMaxSeconds = max(self.redLightMinSeconds, redLightMaxSeconds)
        self.straightBoostFactor = max(1.0, min(straightBoostFactor, 1.4))
        self.cornerRoundingMeters = max(0, min(cornerRoundingMeters, 30))
        self.gpsDriftMeters = max(0, min(gpsDriftMeters, 8))
        self.randomSeed = randomSeed == 0 ? 1 : randomSeed
    }

    public static func realistic(seed: UInt64 = UInt64.random(in: 1...UInt64.max)) -> DynamicTrafficOptions {
        DynamicTrafficOptions(randomSeed: seed)
    }
}

public struct DrivingCompiler: DrivingCompiling {
    public init() {}

    public func compile(route: RoutePlan, profile: VehicleProfile) throws -> DrivingResult {
        try compile(route: route, profile: profile, dynamicTraffic: nil)
    }

    public func compile(
        route: RoutePlan,
        profile: VehicleProfile,
        dynamicTraffic: DynamicTrafficOptions?
    ) throws -> DrivingResult {
        let geometry = try RouteValidator.validate(route)
        let plan = try SpeedPlanner.plan(route: route, profile: profile, dynamicTraffic: dynamicTraffic)
        var leg = try DrivingTimelineBuilder.build(plan: plan, geometry: geometry)
        if let options = dynamicTraffic {
            leg = try GPSPathRealism.apply(
                to: leg,
                cornerRoundingMeters: options.cornerRoundingMeters,
                gpsDriftMeters: options.gpsDriftMeters,
                seed: options.randomSeed
            )
        }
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
