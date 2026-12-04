import XCTest
import Foundation
import LocationContracts
@testable import DrivingCore

func testCoordinate(_ latitude: Double, _ longitude: Double) throws -> Coordinate {
    try Coordinate(latitude: latitude, longitude: longitude)
}

func testPolicy(authorized: Bool = true) -> RouteContentPolicy {
    RouteContentPolicy(simulationAuthorized: authorized, attribution: "Synthetic test fixture")
}

func testAnnotation(
    edgeIndex: Int,
    providerDistance: Double? = nil,
    duration: Double? = 30,
    speedLimit: Double? = 30,
    congestion: TrafficCongestion = .unknown,
    provenance: TrafficProvenance = .estimatedTraffic
) -> SegmentAnnotation {
    SegmentAnnotation(
        edgeIndex: edgeIndex,
        providerDistanceMeters: providerDistance,
        durationSeconds: duration,
        speedLimitMPS: speedLimit,
        congestion: congestion,
        provenance: provenance
    )
}

func testRoute(
    vertices: [Coordinate],
    annotations: [SegmentAnnotation]? = nil,
    legs: [RouteLegRange]? = nil,
    estimatedDuration: Double? = nil,
    policy: RouteContentPolicy = testPolicy(),
    geometryVersion: String? = nil
) -> RoutePlan {
    let edgeCount = max(0, vertices.count - 1)
    return RoutePlan(
        geometryVersion: geometryVersion ?? RouteGeometryVersion.digest(for: vertices),
        vertices: vertices,
        legs: legs ?? (edgeCount > 0 ? [RouteLegRange(startEdge: 0, endEdgeExclusive: edgeCount)] : []),
        annotations: annotations ?? (0..<edgeCount).map { testAnnotation(edgeIndex: $0) },
        retrievedAt: Date(timeIntervalSince1970: 1_700_000_000),
        estimatedDurationSeconds: estimatedDuration,
        policy: policy
    )
}

func straightVertices(edgeCount: Int = 2, edgeDegrees: Double = 0.01) throws -> [Coordinate] {
    try (0...edgeCount).map { try testCoordinate(0, Double($0) * edgeDegrees) }
}

func timedRoute(
    edgeCount: Int = 2,
    durations: [Double]? = nil,
    speedLimit: Double? = 30,
    estimatedDuration: Double? = nil
) throws -> RoutePlan {
    let vertices = try straightVertices(edgeCount: edgeCount)
    let geometry = try PathGeometry(vertices: vertices)
    let durations = durations ?? Array(repeating: 60, count: edgeCount)
    let annotations = (0..<edgeCount).map { index in
        testAnnotation(
            edgeIndex: index,
            providerDistance: geometry.cumulativeMeters[index + 1] - geometry.cumulativeMeters[index],
            duration: durations[index],
            speedLimit: speedLimit,
            congestion: index == 0 ? .low : .severe
        )
    }
    return testRoute(
        vertices: vertices,
        annotations: annotations,
        estimatedDuration: estimatedDuration ?? durations.reduce(0, +)
    )
}

func median(_ values: [Double]) -> Double {
    let sorted = values.sorted()
    guard !sorted.isEmpty else { return 0 }
    return sorted[sorted.count / 2]
}

func syntheticMapboxJSON(
    distances: [Double] = [1112, 1112, 111.2],
    durations: [Double] = [45, 240, 20],
    includeOptionalArrays: Bool = true,
    geometryType: String = "LineString",
    coordinates: String = "[[0,0],[0.01,0],[0.02,0],[0.02,0.001]]",
    routeDuration: Double? = 305,
    annotationOverrides: String? = nil
) -> String {
    let firstOptional = includeOptionalArrays
        ? ",\"speed\":[24.7,4.6],\"congestion\":[\"low\",\"severe\"],\"maxspeed\":[{\"speed\":60,\"unit\":\"mph\"},{\"speed\":90,\"unit\":\"km/h\"}]"
        : ""
    let secondOptional = includeOptionalArrays
        ? ",\"speed\":[5.5],\"congestion\":[\"moderate\"],\"maxspeed\":[{\"unknown\":true}]"
        : ""
    let firstAnnotation = annotationOverrides ?? "{\"distance\":[\(distances[0]),\(distances[1])],\"duration\":[\(durations[0]),\(durations[1])]\(firstOptional)}"
    let secondAnnotation = "{\"distance\":[\(distances[2])],\"duration\":[\(durations[2])]\(secondOptional)}"
    let durationText = routeDuration.map { String($0) } ?? "null"
    return """
    {"code":"Ok","routes":[{"geometry":{"type":"\(geometryType)","coordinates":\(coordinates)},"duration":\(durationText),"legs":[{"annotation":\(firstAnnotation)},{"annotation":\(secondAnnotation)}]}]}
    """
}

func assertAsyncThrows(
    _ operation: () async throws -> Void,
    validate: (Error) -> Void,
    file: StaticString = #filePath,
    line: UInt = #line
) async {
    do {
        try await operation()
        XCTFail("unexpected success", file: file, line: line)
    } catch {
        validate(error)
    }
}

actor FakeHTTPClient: HTTPClient {
    enum Behavior {
        case response(HTTPResponse)
        case failure(Error)
    }

    private var behavior: Behavior
    private(set) var requests: [String] = []

    init(behavior: Behavior) {
        self.behavior = behavior
    }

    var requestCount: Int { requests.count }

    func get(_ request: URLRequest) async throws -> HTTPResponse {
        var sanitized = "<missing>"
        if let url = request.url, var components = URLComponents(url: url, resolvingAgainstBaseURL: false) {
            components.queryItems = components.queryItems?.map { item in
                item.name == "access_token" ? URLQueryItem(name: item.name, value: "<redacted>") : item
            }
            sanitized = components.url?.absoluteString ?? "<missing>"
        }
        requests.append(sanitized)
        switch behavior {
        case .response(let response): return response
        case .failure(let error): throw error
        }
    }
}
