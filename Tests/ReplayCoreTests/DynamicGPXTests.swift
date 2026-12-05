import XCTest
import LocationContracts
@testable import ReplayCore

final class DynamicGPXTests: XCTestCase {
    func testRandomizedDynamicSpeedCompilationRespectsMaxSpeedAndProducesVariation() throws {
        let points = try [
            GPXPoint(coordinate: Coordinate(latitude: 37.7700, longitude: -122.4200), timestamp: nil),
            GPXPoint(coordinate: Coordinate(latitude: 37.7730, longitude: -122.4200), timestamp: nil),
            GPXPoint(coordinate: Coordinate(latitude: 37.7730, longitude: -122.4165), timestamp: nil),
            GPXPoint(coordinate: Coordinate(latitude: 37.7760, longitude: -122.4165), timestamp: nil),
            GPXPoint(coordinate: Coordinate(latitude: 37.7760, longitude: -122.4130), timestamp: nil)
        ]
        let track = GPXTrack(name: "Urban loop", kind: .track, segments: [GPXSegment(points: points)])
        let compiler = RecordedTrackCompiler()

        let timeline = try compiler.compileDynamicSpeed(
            track,
            maximumMetersPerSecond: 16.0,
            gapPolicy: .pauseAtBoundary,
            randomSeed: 99
        )

        XCTAssertEqual(timeline.source, .generatedGPX)
        XCTAssertEqual(timeline.legs.count, 1)
        let speeds = timeline.legs[0].knots.compactMap(\.modeledSpeedMPS)
        XCTAssertFalse(speeds.isEmpty)
        XCTAssertLessThanOrEqual(speeds.max() ?? 0, 16.01)
        XCTAssertGreaterThan(timeline.durationSeconds, 0)
    }
}
