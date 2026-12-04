import Foundation
import LocationContracts

/// Decodes a bounded Mapbox-Directions-like response into the frozen route model.
/// The schema is used only for authorized or synthetic fixture content; decoding
/// never grants content permission by itself.
public enum RouteNormalizer {
    public static let maximumResponseBytes = 20 * 1024 * 1024

    public static func normalize(
        data: Data,
        retrievedAt: Date,
        policy: RouteContentPolicy,
        provenance: TrafficProvenance = .estimatedTraffic
    ) throws -> RoutePlan {
        guard !Task.isCancelled else { throw DrivingError.cancelled }
        guard data.count <= maximumResponseBytes else { throw DrivingError.responseLimitExceeded }
        let response: DirectionsResponse
        do {
            response = try JSONDecoder().decode(DirectionsResponse.self, from: data)
        } catch {
            throw DrivingError.malformedResponse
        }
        guard response.code == "Ok", let routes = response.routes, !routes.isEmpty else {
            throw DrivingError.noRoute
        }
        let dto = routes[0]
        guard dto.geometry.type == "LineString", dto.geometry.coordinates.count >= 2 else {
            throw DrivingError.malformedResponse
        }
        guard dto.geometry.coordinates.count <= RouteValidator.maximumVertices else {
            throw DrivingError.responseLimitExceeded
        }

        var vertices: [Coordinate] = []
        vertices.reserveCapacity(dto.geometry.coordinates.count)
        for pair in dto.geometry.coordinates {
            guard pair.count == 2, pair[0].isFinite, pair[1].isFinite,
                  let coordinate = try? Coordinate(latitude: pair[1], longitude: pair[0]) else {
                throw DrivingError.malformedResponse
            }
            vertices.append(coordinate)
        }
        let edgeCount = vertices.count - 1

        var annotations: [SegmentAnnotation] = []
        var ranges: [RouteLegRange] = []
        var edgeOffset = 0
        for leg in dto.legs {
            if Task.isCancelled { throw DrivingError.cancelled }
            // A closure cannot be represented in RoutePlan. Refuse rather than erase it.
            if leg.closures?.isEmpty == false || leg.incidents?.contains(where: { $0.closed == true }) == true {
                throw DrivingError.noRoute
            }
            guard let annotation = leg.annotation,
                  let distances = annotation.distance,
                  let durations = annotation.duration else {
                throw DrivingError.malformedResponse
            }
            let legEdgeCount = distances.count
            guard legEdgeCount > 0, durations.count == legEdgeCount else {
                throw DrivingError.malformedResponse
            }
            if let speeds = annotation.speed, speeds.count != legEdgeCount { throw DrivingError.malformedResponse }
            if let congestion = annotation.congestion, congestion.count != legEdgeCount { throw DrivingError.malformedResponse }
            if let maxspeed = annotation.maxspeed, maxspeed.count != legEdgeCount { throw DrivingError.malformedResponse }
            guard edgeOffset + legEdgeCount <= edgeCount else { throw DrivingError.malformedResponse }

            for index in 0..<legEdgeCount {
                let speedLimit: Double?
                if let maxspeed = annotation.maxspeed {
                    speedLimit = convertSpeedLimit(maxspeed[index])
                } else {
                    speedLimit = nil
                }
                let congestionValue = annotation.congestion?[index].flatMap(TrafficCongestion.init(rawValue:)) ?? .unknown
                annotations.append(SegmentAnnotation(
                    edgeIndex: edgeOffset + index,
                    providerDistanceMeters: distances[index],
                    durationSeconds: durations[index],
                    speedLimitMPS: speedLimit,
                    congestion: congestionValue,
                    provenance: provenance
                ))
            }
            ranges.append(RouteLegRange(startEdge: edgeOffset, endEdgeExclusive: edgeOffset + legEdgeCount))
            edgeOffset += legEdgeCount
        }
        guard edgeOffset == edgeCount, !ranges.isEmpty else { throw DrivingError.malformedResponse }

        let plan = RoutePlan(
            geometryVersion: RouteGeometryVersion.digest(for: vertices),
            vertices: vertices,
            legs: ranges,
            annotations: annotations,
            retrievedAt: retrievedAt,
            estimatedDurationSeconds: dto.duration,
            policy: policy
        )
        _ = try RouteValidator.validate(plan)
        return plan
    }

    private static func convertSpeedLimit(_ entry: MaxSpeedEntry?) -> Double? {
        guard let entry, entry.unknown != true, entry.none != true,
              let speed = entry.speed, speed.isFinite, speed > 0 else { return nil }
        switch entry.unit?.lowercased() {
        case "mph": return speed * 0.44704
        case "km/h", "kph", "kmh": return speed / 3.6
        default: return nil
        }
    }
}

private struct DirectionsResponse: Decodable {
    let code: String
    let routes: [RouteDTO]?
}

private struct RouteDTO: Decodable {
    let geometry: GeometryDTO
    let duration: Double?
    let legs: [LegDTO]
}

private struct GeometryDTO: Decodable {
    let type: String
    let coordinates: [[Double]]
}

private struct LegDTO: Decodable {
    let annotation: AnnotationDTO?
    let closures: [ClosureDTO]?
    let incidents: [IncidentDTO]?
}

private struct ClosureDTO: Decodable {
    let geometryIndexStart: Int?
    let geometryIndexEnd: Int?
    enum CodingKeys: String, CodingKey {
        case geometryIndexStart = "geometry_index_start"
        case geometryIndexEnd = "geometry_index_end"
    }
}
private struct IncidentDTO: Decodable {
    let closed: Bool?
}

private struct AnnotationDTO: Decodable {
    let distance: [Double]?
    let duration: [Double]?
    let speed: [Double?]?
    let congestion: [String?]?
    let maxspeed: [MaxSpeedEntry?]?
}

private struct MaxSpeedEntry: Decodable {
    let speed: Double?
    let unit: String?
    let unknown: Bool?
    let none: Bool?
}
