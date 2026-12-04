import Foundation
@preconcurrency import MapKit
import LocationContracts

/// Explicit user-requested Apple Maps directions. Network route geometry is used only after the owner-approved MapKit scope.
public struct AppleMapKitRoutingProvider: RoutingProvider {
    public init() {}
    public func route(_ request: RouteRequest) async throws -> RoutePlan {
        guard request.origin != request.destination, request.waypoints.isEmpty else { throw ContractError.invalidInput }
        let directionsRequest = MKDirections.Request()
        directionsRequest.source = MKMapItem(placemark: MKPlacemark(coordinate: CLLocationCoordinate2D(
            latitude: request.origin.latitude,
            longitude: request.origin.longitude
        )))
        directionsRequest.destination = MKMapItem(placemark: MKPlacemark(coordinate: CLLocationCoordinate2D(
            latitude: request.destination.latitude,
            longitude: request.destination.longitude
        )))
        directionsRequest.transportType = .automobile
        directionsRequest.requestsAlternateRoutes = false

        let response = try await MKDirections(request: directionsRequest).calculate()
        guard let route = response.routes.first else { throw ContractError.invalidResponse }
        let polyline = route.polyline
        guard polyline.pointCount >= 2 else { throw ContractError.invalidResponse }
        var rawCoordinates = [CLLocationCoordinate2D](
            repeating: CLLocationCoordinate2D(latitude: 0, longitude: 0),
            count: polyline.pointCount
        )
        polyline.getCoordinates(&rawCoordinates, range: NSRange(location: 0, length: polyline.pointCount))

        var vertices: [Coordinate] = []
        vertices.reserveCapacity(rawCoordinates.count)
        for raw in rawCoordinates {
            guard let coordinate = try? Coordinate(latitude: raw.latitude, longitude: raw.longitude) else { continue }
            if vertices.last != coordinate { vertices.append(coordinate) }
        }
        guard vertices.count >= 2 else { throw ContractError.invalidResponse }

        let distances = zip(vertices, vertices.dropFirst()).map { $0.0.distance(to: $0.1) }
        let measuredDistance = distances.reduce(0, +)
        guard measuredDistance > 0 else { throw ContractError.invalidResponse }
        let totalDuration = max(route.expectedTravelTime, 0.1)
        let annotations = distances.enumerated().map { index, distance in
            SegmentAnnotation(
                edgeIndex: index,
                providerDistanceMeters: distance,
                durationSeconds: max(totalDuration * distance / measuredDistance, 0.1),
                speedLimitMPS: nil,
                congestion: .unknown,
                provenance: .nonLiveEstimate
            )
        }
        return RoutePlan(
            geometryVersion: RouteGeometryVersion.digest(for: vertices),
            vertices: vertices,
            legs: [RouteLegRange(startEdge: 0, endEdgeExclusive: vertices.count - 1)],
            annotations: annotations,
            retrievedAt: Date(),
            estimatedDurationSeconds: totalDuration,
            policy: RouteContentPolicy(
                simulationAuthorized: true,
                attribution: "Apple Maps directions; route geometry and estimate provided by Apple"
            )
        )
    }
}
