import XCTest
import Foundation
import LocationContracts
@testable import DrivingCore

final class DrivingSuffixTests: XCTestCase, @unchecked Sendable {
    private func baseline() throws -> (RoutePlan, DrivingResult, PlaybackFrame) {
        let route = try timedRoute(edgeCount: 3, durations: [60, 60, 60], speedLimit: 30)
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        let anchor = result.timeline.legs[0].frame(at: min(10, result.timeline.durationSeconds / 2))
        return (route, result, anchor)
    }

    func testSuffixBeginsAtExactAnchor() throws {
        let (route, _, anchor) = try baseline()
        let suffix = try DrivingCompiler().compileRemaining(route: route, profile: VehicleProfile(), anchor: anchor)
        let first = try XCTUnwrap(suffix.knots.first)
        XCTAssertEqual(first.elapsedSeconds, 0)
        XCTAssertEqual(first.coordinate, anchor.coordinate)
        XCTAssertEqual(first.distanceMeters, anchor.distanceMeters, accuracy: 0.000001)
        XCTAssertEqual(first.modeledSpeedMPS ?? -1, anchor.modeledSpeedMPS ?? -2, accuracy: 0.01)
    }

    func testSuffixAbsoluteDistanceAndSameDestination() throws {
        let (route, result, anchor) = try baseline()
        let suffix = try DrivingCompiler().compileRemaining(route: route, profile: VehicleProfile(), anchor: anchor)
        let first = try XCTUnwrap(suffix.knots.first)
        let last = try XCTUnwrap(suffix.knots.last)
        let oldLast = result.timeline.legs[0].knots.last
        XCTAssertEqual(first.distanceMeters, anchor.distanceMeters, accuracy: 0.000001)
        XCTAssertEqual(last.coordinate, oldLast?.coordinate)
        XCTAssertEqual(last.distanceMeters, oldLast?.distanceMeters ?? -1, accuracy: 0.000001)
        XCTAssertEqual(last.modeledSpeedMPS, 0)
    }

    func testRejectsAnchorOffPath() throws {
        let (route, _, anchor) = try baseline()
        let shifted = try testCoordinate(anchor.coordinate.latitude + 0.0001, anchor.coordinate.longitude)
        let bad = PlaybackFrame(
            elapsedSeconds: 0,
            coordinate: shifted,
            distanceMeters: anchor.distanceMeters,
            modeledSpeedMPS: anchor.modeledSpeedMPS,
            modeledCourseDegrees: anchor.modeledCourseDegrees
        )
        XCTAssertThrowsError(try DrivingCompiler().compileRemaining(route: route, profile: VehicleProfile(), anchor: bad)) {
            XCTAssertEqual($0 as? DrivingError, .anchorOffPath)
        }
    }

    func testRejectsAnchorPastEndOrMissingSpeed() throws {
        let (route, result, anchor) = try baseline()
        let geometry = try PathGeometry(vertices: route.vertices)
        let end = PlaybackFrame(
            elapsedSeconds: 0,
            coordinate: try XCTUnwrap(route.vertices.last),
            distanceMeters: geometry.totalMeters + 0.1,
            modeledSpeedMPS: 1
        )
        XCTAssertThrowsError(try DrivingCompiler().compileRemaining(route: route, profile: VehicleProfile(), anchor: end)) {
            XCTAssertEqual($0 as? DrivingError, .anchorPastEnd)
        }
        let missing = PlaybackFrame(
            elapsedSeconds: anchor.elapsedSeconds,
            coordinate: anchor.coordinate,
            distanceMeters: anchor.distanceMeters,
            modeledSpeedMPS: nil,
            modeledCourseDegrees: anchor.modeledCourseDegrees
        )
        XCTAssertThrowsError(try DrivingCompiler().compileRemaining(route: route, profile: VehicleProfile(), anchor: missing)) {
            XCTAssertEqual($0 as? DrivingError, .missingAnchorSpeed)
        }
        XCTAssertGreaterThan(result.timeline.durationSeconds, 0)
    }

    func testRejectsInfeasibleHardLimit() throws {
        let route = try timedRoute(edgeCount: 1, durations: [60], speedLimit: 30)
        let geometry = try PathGeometry(vertices: route.vertices)
        let distance = geometry.totalMeters - 2
        let anchor = PlaybackFrame(
            elapsedSeconds: 0,
            coordinate: geometry.coordinate(at: distance),
            distanceMeters: distance,
            modeledSpeedMPS: 30,
            modeledCourseDegrees: 90
        )
        XCTAssertThrowsError(try DrivingCompiler().compileRemaining(route: route, profile: VehicleProfile(), anchor: anchor)) {
            XCTAssertEqual($0 as? DrivingError, .infeasibleAnchor)
        }
    }

    func testSlowerTrafficDoesNotInstantlyResetSpeed() throws {
        let (route, _, anchor) = try baseline()
        let slowAnnotations = route.annotations.map { annotation in
            testAnnotation(
                edgeIndex: annotation.edgeIndex,
                providerDistance: annotation.providerDistanceMeters,
                duration: 300,
                speedLimit: annotation.speedLimitMPS,
                congestion: .severe
            )
        }
        let slower = testRoute(vertices: route.vertices, annotations: slowAnnotations)
        let suffix = try DrivingCompiler().compileRemaining(route: slower, profile: VehicleProfile(), anchor: anchor)
        XCTAssertGreaterThan(suffix.knots.count, 1)
        let firstSpeed = try XCTUnwrap(suffix.knots[0].modeledSpeedMPS)
        let secondSpeed = try XCTUnwrap(suffix.knots[1].modeledSpeedMPS)
        let dt = suffix.knots[1].elapsedSeconds - suffix.knots[0].elapsedSeconds
        XCTAssertGreaterThan(secondSpeed, 3)
        XCTAssertLessThanOrEqual(firstSpeed - secondSpeed, 2 * dt + 0.05)
    }

    func testStoppedAnchorRejected() throws {
        let (route, _, anchor) = try baseline()
        let stopped = PlaybackFrame(
            elapsedSeconds: anchor.elapsedSeconds, coordinate: anchor.coordinate,
            distanceMeters: anchor.distanceMeters, modeledSpeedMPS: 0
        )
        XCTAssertThrowsError(try DrivingCompiler().compileRemaining(route: route, profile: VehicleProfile(), anchor: stopped)) {
            XCTAssertEqual($0 as? DrivingError, .missingAnchorSpeed)
        }
    }

    func testFutureSuffixDeterministic() throws {
        let (route, _, anchor) = try baseline()
        let first = try DrivingCompiler().compileRemaining(route: route, profile: VehicleProfile(), anchor: anchor)
        let second = try DrivingCompiler().compileRemaining(route: route, profile: VehicleProfile(), anchor: anchor)
        XCTAssertEqual(first, second)
    }

    func testChangedGeometryNotSplicedByCallerContract() throws {
        let (_, _, anchor) = try baseline()
        let changedVertices = [
            try testCoordinate(0.001, 0),
            try testCoordinate(0.001, 0.01),
            try testCoordinate(0.001, 0.02),
            try testCoordinate(0.001, 0.03)
        ]
        let changed = testRoute(vertices: changedVertices, annotations: (0..<3).map { testAnnotation(edgeIndex: $0, duration: 60) })
        XCTAssertNotEqual(changed.geometryVersion, RouteGeometryVersion.digest(for: try straightVertices(edgeCount: 3)))
        XCTAssertThrowsError(try DrivingCompiler().compileRemaining(route: changed, profile: VehicleProfile(), anchor: anchor)) {
            XCTAssertEqual($0 as? DrivingError, .anchorOffPath)
        }
    }
}
