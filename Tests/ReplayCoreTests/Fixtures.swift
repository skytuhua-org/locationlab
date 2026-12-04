import Foundation
import LocationContracts

enum ReplayTestFixtures {
    static func data(_ xml: String) -> Data { Data(xml.utf8) }

    static func fixtureData(named name: String) -> Data {
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        return try! Data(contentsOf: root.appendingPathComponent("Fixtures/GPX/\(name)"))
    }

    static func coordinate(_ latitude: Double, _ longitude: Double) -> Coordinate {
        // Test fixtures are static and valid unless a test intentionally constructs invalid XML text.
        try! Coordinate(latitude: latitude, longitude: longitude)
    }

    static func point(
        _ latitude: Double,
        _ longitude: Double,
        timestamp: Date? = nil,
        elevationMeters: Double? = nil
    ) -> GPXPoint {
        GPXPoint(coordinate: coordinate(latitude, longitude), timestamp: timestamp, elevationMeters: elevationMeters)
    }

    static func date(_ seconds: Double, fractional: Bool = false) -> Date {
        Date(timeIntervalSince1970: seconds)
    }

    static func track(
        name: String? = nil,
        kind: GPXTrackKind = .track,
        segments: [[GPXPoint]]
    ) -> GPXTrack {
        GPXTrack(name: name, kind: kind, segments: segments.map(GPXSegment.init(points:)))
    }

    static func xmlDocument(body: String, namespace: String? = "http://www.topografix.com/GPX/1/1", version: String = "1.1") -> String {
        let namespaceAttribute = namespace.map { " xmlns=\"\($0)\"" } ?? ""
        return """
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="\(version)" creator="LocationLabTests"\(namespaceAttribute)>
        \(body)
        </gpx>
        """
    }
}
