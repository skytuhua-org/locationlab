import Foundation
import LocationContracts

enum TestFixtureError: Error, Equatable {
    case noResponse
    case providerFailed
    case sensitiveFailure
}

func fixtureCoordinate(_ latitude: Double = 37.0, _ longitude: Double = -122.0) -> Coordinate {
    try! Coordinate(latitude: latitude, longitude: longitude)
}

func fixtureFrame(elapsed: Double = 0, distance: Double = 0, coordinate: Coordinate = fixtureCoordinate()) -> PlaybackFrame {
    PlaybackFrame(elapsedSeconds: elapsed, coordinate: coordinate, distanceMeters: distance, modeledSpeedMPS: 10, modeledCourseDegrees: 90)
}

func fixtureLeg(duration: Double = 20, gap: Double? = nil, startDistance: Double = 0) -> TimelineLeg {
    let end = fixtureCoordinate(37.0, -121.999)
    return try! TimelineLeg(knots: [
        fixtureFrame(elapsed: 0, distance: startDistance),
        fixtureFrame(elapsed: duration, distance: startDistance + 100, coordinate: end)
    ], sourceGapBeforeSeconds: gap)
}

func fixtureTimeline(source: TimelineSource = .recordedGPX, duration: Double = 20, legs: [TimelineLeg]? = nil) -> Timeline {
    try! Timeline(source: source, legs: legs ?? [fixtureLeg(duration: duration)])
}

func fixtureTrack(name: String? = "Fixture", timed: Bool = true, segmentCount: Int = 1) -> GPXTrack {
    let segments = (0..<segmentCount).map { segment in
        GPXSegment(points: [
            GPXPoint(coordinate: fixtureCoordinate(37 + Double(segment) * 0.01, -122), timestamp: timed ? Date(timeIntervalSince1970: 0) : nil),
            GPXPoint(coordinate: fixtureCoordinate(37.001 + Double(segment) * 0.01, -122), timestamp: timed ? Date(timeIntervalSince1970: 20) : nil)
        ])
    }
    return GPXTrack(name: name, kind: .track, segments: segments)
}

func fixtureDocument(trackCount: Int = 1, timed: Bool = true, segmentCount: Int = 1, diagnostics: [ImportDiagnostic] = [], waypoints: [GPXPoint] = []) -> GPXDocument {
    let tracks = (0..<trackCount).map { fixtureTrack(name: "Track \($0)", timed: timed, segmentCount: segmentCount) }
    return GPXDocument(tracks: tracks, waypoints: waypoints, diagnostics: diagnostics, originalSHA256: String(repeating: "a", count: 64))
}

func fixtureRoutePlan(authorized: Bool = true, version: String = "v1", vertices: [Coordinate]? = nil, retrievedAt: Date = Date(timeIntervalSince1970: 100), provenance: TrafficProvenance = .estimatedTraffic) -> RoutePlan {
    let points = vertices ?? [fixtureCoordinate(37, -122), fixtureCoordinate(37.001, -122), fixtureCoordinate(37.001, -122.001)]
    let annotations = points.indices.dropLast().map {
        SegmentAnnotation(edgeIndex: $0, providerDistanceMeters: 100, durationSeconds: 20, speedLimitMPS: 15, congestion: .low, provenance: provenance)
    }
    return RoutePlan(
        geometryVersion: version,
        vertices: points,
        legs: [RouteLegRange(startEdge: 0, endEdgeExclusive: max(0, points.count - 1))],
        annotations: annotations,
        retrievedAt: retrievedAt,
        estimatedDurationSeconds: 40,
        policy: RouteContentPolicy(simulationAuthorized: authorized, attribution: "Fixture attribution")
    )
}

func fixtureDrivingResult(source: TimelineSource = .generatedDriving) -> DrivingResult {
    DrivingResult(timeline: fixtureTimeline(source: source, duration: 40), warnings: ["Modeled traffic timing"])
}
