import Foundation
import LocationContracts

/// Validates a normalized route without mutating it. Validation is deliberately
/// stricter than decoding: compile-time use is allowed only after every semantic
/// invariant in the frozen driving contract holds.
public enum RouteValidator {
    public static let maximumVertices = 100_000
    public static let maximumGeneratedKnots = 500_000
    public static let maximumDurationSeconds = 24 * 60 * 60.0

    @discardableResult
    public static func validate(_ route: RoutePlan) throws -> PathGeometry {
        guard !Task.isCancelled else { throw DrivingError.cancelled }
        guard route.policy.simulationAuthorized else { throw DrivingError.unauthorizedContent }
        guard !route.geometryVersion.isEmpty else { throw DrivingError.invalidGeometryVersion }
        guard route.vertices.count >= 2 else { throw DrivingError.invalidGeometry }
        guard route.vertices.count <= maximumVertices else { throw DrivingError.responseLimitExceeded }

        let edgeCount = route.vertices.count - 1
        guard route.annotations.count == edgeCount else { throw DrivingError.invalidAnnotationAlignment }
        for (index, annotation) in route.annotations.enumerated() {
            if Task.isCancelled { throw DrivingError.cancelled }
            guard annotation.edgeIndex == index else { throw DrivingError.invalidAnnotationAlignment }
            try validateNonnegative(annotation.providerDistanceMeters)
            try validateNonnegative(annotation.durationSeconds)
            if let speedLimit = annotation.speedLimitMPS {
                guard speedLimit.isFinite, speedLimit > 0 else { throw DrivingError.invalidNumericField }
            }
        }

        guard !route.legs.isEmpty else { throw DrivingError.invalidLegRanges }
        var expectedStart = 0
        for leg in route.legs {
            guard leg.startEdge == expectedStart,
                  leg.endEdgeExclusive > leg.startEdge,
                  leg.endEdgeExclusive <= edgeCount else { throw DrivingError.invalidLegRanges }
            expectedStart = leg.endEdgeExclusive
        }
        guard expectedStart == edgeCount else { throw DrivingError.invalidLegRanges }

        if let eta = route.estimatedDurationSeconds {
            guard eta.isFinite, eta >= 0 else { throw DrivingError.invalidNumericField }
        }

        let geometry: PathGeometry
        do {
            geometry = try PathGeometry(vertices: route.vertices)
        } catch {
            throw DrivingError.invalidGeometry
        }

        guard geometry.totalMeters > 0 else { throw DrivingError.unsupportedZeroDistanceRoute }
        if route.estimatedDurationSeconds == 0 { throw DrivingError.invalidNumericField }
        for index in 0..<edgeCount {
            let edgeDistance = geometry.cumulativeMeters[index + 1] - geometry.cumulativeMeters[index]
            if edgeDistance > 0, route.annotations[index].durationSeconds == 0 {
                throw DrivingError.zeroDurationOnMovingEdge
            }
            if edgeDistance == 0, (route.annotations[index].providerDistanceMeters ?? 0) > 0 {
                throw DrivingError.invalidNumericField
            }
        }
        return geometry
    }

    private static func validateNonnegative(_ value: Double?) throws {
        if let value {
            guard value.isFinite, value >= 0 else { throw DrivingError.invalidNumericField }
        }
    }
}
