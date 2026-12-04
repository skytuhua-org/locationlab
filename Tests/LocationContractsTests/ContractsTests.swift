import XCTest
@testable import LocationContracts

final class ContractsTests: XCTestCase {
    func testCoordinateRejectsInvalid() throws {
        XCTAssertThrowsError(try Coordinate(latitude: .nan, longitude: 0))
        XCTAssertThrowsError(try Coordinate(latitude: 91, longitude: 0))
        XCTAssertThrowsError(try Coordinate(latitude: 0, longitude: -.infinity))
    }
    func testAntimeridianAndEndpoints() throws {
        let a = try Coordinate(latitude: 0, longitude: 179.9)
        let b = try Coordinate(latitude: 0, longitude: -179.9)
        XCTAssertEqual(a.distance(to: b), 22_239, accuracy: 5)
        let g = try PathGeometry(vertices: [a, a, b])
        XCTAssertEqual(g.coordinate(at: 0), a)
        XCTAssertEqual(g.coordinate(at: g.totalMeters), b)
        XCTAssertEqual(abs(g.coordinate(at: g.totalMeters/2).longitude), 180, accuracy: 0.0001)
    }
    func testGeometryDoesNotCutCorners() throws {
        let a = try Coordinate(latitude: 0, longitude: 0)
        let b = try Coordinate(latitude: 0, longitude: 0.001)
        let c = try Coordinate(latitude: 0.001, longitude: 0.001)
        let g = try PathGeometry(vertices: [a,b,c])
        XCTAssertEqual(g.coordinate(at: g.cumulativeMeters[1]), b)
        XCTAssertEqual(g.coordinate(at: g.totalMeters*0.75).longitude, 0.001, accuracy: 0.00000001)
    }
    func testTimelinePreservesDwellAndEndpoints() throws {
        let a = try Coordinate(latitude: 0, longitude: 0)
        let b = try Coordinate(latitude: 0, longitude: 0.001)
        let d = a.distance(to: b)
        let leg = try TimelineLeg(knots: [
            PlaybackFrame(elapsedSeconds: 0, coordinate: a, distanceMeters: 0),
            PlaybackFrame(elapsedSeconds: 10, coordinate: a, distanceMeters: 0),
            PlaybackFrame(elapsedSeconds: 20, coordinate: b, distanceMeters: d)])
        XCTAssertEqual(leg.frame(at: 5).coordinate, a)
        XCTAssertEqual(leg.frame(at: 15).distanceMeters, d/2, accuracy: 0.001)
        XCTAssertEqual(leg.frame(at: 20).coordinate, b)
        XCTAssertEqual(leg.frame(at: 100).coordinate, b)
        XCTAssertEqual(leg.frame(at: 15), leg.frame(at: 15))
    }
    func testRejectsBrokenTimeline() throws {
        let a = try Coordinate(latitude: 0, longitude: 0)
        let k = PlaybackFrame(elapsedSeconds: 0, coordinate: a, distanceMeters: 0)
        XCTAssertThrowsError(try TimelineLeg(knots: []))
        XCTAssertThrowsError(try TimelineLeg(knots: [k,k]))
        XCTAssertThrowsError(try Timeline(source: .recordedGPX, legs: []))
        XCTAssertThrowsError(try VehicleProfile(accelerationMPS2: 0))
    }
    func testGapNotCountedInPlayableDuration() throws {
        let a = try Coordinate(latitude: 0, longitude: 0)
        let leg = try TimelineLeg(knots: [PlaybackFrame(elapsedSeconds: 0, coordinate: a, distanceMeters: 0)], sourceGapBeforeSeconds: 60)
        let timeline = try Timeline(source: .recordedGPX, legs: [leg,leg])
        XCTAssertEqual(timeline.durationSeconds, 0)
        XCTAssertEqual(timeline.legs[1].sourceGapBeforeSeconds, 60)
    }
}
