import Foundation

public enum TrafficCongestion: String, Equatable, Sendable { case unknown, low, moderate, heavy, severe }
public enum TrafficProvenance: String, Equatable, Sendable { case estimatedTraffic, nonLiveEstimate, modeled, unknown }
public struct SegmentAnnotation: Equatable, Sendable {
    public let edgeIndex: Int // vertices[i] -> vertices[i+1], original provider geometry
    public let providerDistanceMeters: Double?
    public let durationSeconds: Double?
    public let speedLimitMPS: Double?
    public let congestion: TrafficCongestion
    public let provenance: TrafficProvenance
    public init(edgeIndex: Int, providerDistanceMeters: Double?, durationSeconds: Double?, speedLimitMPS: Double?,
                congestion: TrafficCongestion = .unknown, provenance: TrafficProvenance = .unknown) {
        self.edgeIndex = edgeIndex; self.providerDistanceMeters = providerDistanceMeters; self.durationSeconds = durationSeconds
        self.speedLimitMPS = speedLimitMPS; self.congestion = congestion; self.provenance = provenance
    }
}
public struct RouteLegRange: Equatable, Sendable {
    public let startEdge: Int
    public let endEdgeExclusive: Int
    public init(startEdge: Int, endEdgeExclusive: Int) { self.startEdge = startEdge; self.endEdgeExclusive = endEdgeExclusive }
}
public struct RouteContentPolicy: Equatable, Sendable {
    public let simulationAuthorized: Bool
    public let exportAuthorized: Bool
    public let persistentStorageAuthorized: Bool
    public let attribution: String
    public init(simulationAuthorized: Bool, exportAuthorized: Bool = false, persistentStorageAuthorized: Bool = false, attribution: String) {
        self.simulationAuthorized = simulationAuthorized; self.exportAuthorized = exportAuthorized
        self.persistentStorageAuthorized = persistentStorageAuthorized; self.attribution = attribution
    }
}
public struct RoutePlan: Equatable, Sendable {
    public let geometryVersion: String // stable across identical ordered coordinates
    public let vertices: [Coordinate]
    public let legs: [RouteLegRange]
    public let annotations: [SegmentAnnotation]
    public let retrievedAt: Date
    public let estimatedDurationSeconds: Double?
    public let policy: RouteContentPolicy
    public init(geometryVersion: String, vertices: [Coordinate], legs: [RouteLegRange], annotations: [SegmentAnnotation],
                retrievedAt: Date, estimatedDurationSeconds: Double?, policy: RouteContentPolicy) {
        self.geometryVersion = geometryVersion; self.vertices = vertices; self.legs = legs; self.annotations = annotations
        self.retrievedAt = retrievedAt; self.estimatedDurationSeconds = estimatedDurationSeconds; self.policy = policy
    }
}
public struct RouteRequest: Equatable, Sendable {
    public let origin: Coordinate
    public let destination: Coordinate
    public let waypoints: [Coordinate]
    public init(origin: Coordinate, destination: Coordinate, waypoints: [Coordinate] = []) {
        self.origin = origin; self.destination = destination; self.waypoints = waypoints
    }
}
public struct VehicleProfile: Equatable, Sendable {
    public let accelerationMPS2: Double
    public let brakingMPS2: Double
    public let lateralAccelerationMPS2: Double
    public let maximumSpeedMPS: Double
    public let fallbackSpeedMPS: Double
    public init(accelerationMPS2: Double = 1.5, brakingMPS2: Double = 2, lateralAccelerationMPS2: Double = 1.5,
                maximumSpeedMPS: Double = 33.33, fallbackSpeedMPS: Double = 13.89) throws {
        let values = [accelerationMPS2, brakingMPS2, lateralAccelerationMPS2, maximumSpeedMPS, fallbackSpeedMPS]
        guard values.allSatisfy({ $0.isFinite && $0 > 0 }), fallbackSpeedMPS <= maximumSpeedMPS else { throw ContractError.invalidProfile }
        self.accelerationMPS2 = accelerationMPS2; self.brakingMPS2 = brakingMPS2; self.lateralAccelerationMPS2 = lateralAccelerationMPS2
        self.maximumSpeedMPS = maximumSpeedMPS; self.fallbackSpeedMPS = fallbackSpeedMPS
    }
}
public struct DrivingResult: Equatable, Sendable {
    public let timeline: Timeline
    public let warnings: [String] // static, coordinate-free messages
    public init(timeline: Timeline, warnings: [String] = []) { self.timeline = timeline; self.warnings = warnings }
}
public protocol RoutingProvider: Sendable { func route(_ request: RouteRequest) async throws -> RoutePlan }
public protocol DrivingCompiling: Sendable {
    func compile(route: RoutePlan, profile: VehicleProfile) throws -> DrivingResult
    /// Anchor lies on the original geometry at the given cumulative distance. The first
    /// suffix knot has time zero, the same coordinate, absolute distance and modeled speed.
    func compileRemaining(route: RoutePlan, profile: VehicleProfile, anchor: PlaybackFrame) throws -> TimelineLeg
}
