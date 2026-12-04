import XCTest
import Foundation
import LocationContracts
@testable import DrivingCore

final class DrivingCompilerTests: XCTestCase, @unchecked Sendable {
    func testStartAndFinishAtRest() throws {
        let result = try DrivingCompiler().compile(route: timedRoute(), profile: VehicleProfile())
        let knots = result.timeline.legs[0].knots
        XCTAssertEqual(knots.first?.modeledSpeedMPS, 0)
        XCTAssertEqual(knots.last?.modeledSpeedMPS, 0)
    }

    func testClearHighwayFasterThanCongestedHighway() throws {
        let route = try timedRoute(durations: [45, 240], estimatedDuration: 285)
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        let geometry = try PathGeometry(vertices: route.vertices)
        let edgeLength = geometry.cumulativeMeters[1]
        let knots = result.timeline.legs[0].knots
        let clear = knots.filter { $0.distanceMeters > edgeLength * 0.3 && $0.distanceMeters < edgeLength * 0.75 }.compactMap(\.modeledSpeedMPS)
        let congested = knots.filter { $0.distanceMeters > edgeLength * 1.3 && $0.distanceMeters < edgeLength * 1.75 }.compactMap(\.modeledSpeedMPS)
        XCTAssertFalse(clear.isEmpty)
        XCTAssertFalse(congested.isEmpty)
        XCTAssertGreaterThan(median(clear), median(congested) * 2)
    }

    func testBrakesBeforeRightAngle() throws {
        let vertices = [
            try testCoordinate(0, 0),
            try testCoordinate(0, 0.01),
            try testCoordinate(0.01, 0.01)
        ]
        let geometry = try PathGeometry(vertices: vertices)
        let route = testRoute(vertices: vertices, annotations: [
            testAnnotation(edgeIndex: 0, providerDistance: geometry.cumulativeMeters[1], duration: 40, speedLimit: 30),
            testAnnotation(edgeIndex: 1, providerDistance: geometry.cumulativeMeters[2] - geometry.cumulativeMeters[1], duration: 40, speedLimit: 30)
        ])
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        let bendDistance = geometry.cumulativeMeters[1]
        let knots = result.timeline.legs[0].knots
        let approach = knots.filter { $0.distanceMeters >= bendDistance - 15 && $0.distanceMeters <= bendDistance }.compactMap(\.modeledSpeedMPS)
        let overallMax = knots.compactMap(\.modeledSpeedMPS).max() ?? 0
        XCTAssertLessThan(approach.max() ?? 0, overallMax * 0.6)
    }

    func testAccelerationAndBrakingBounds() throws {
        let profile = try VehicleProfile(accelerationMPS2: 1.5, brakingMPS2: 2, lateralAccelerationMPS2: 1.5, maximumSpeedMPS: 33.33, fallbackSpeedMPS: 13.89)
        let result = try DrivingCompiler().compile(route: timedRoute(), profile: profile)
        let knots = result.timeline.legs[0].knots
        for (a, b) in zip(knots, knots.dropFirst()) {
            let ds = b.distanceMeters - a.distanceMeters
            guard ds > 0, let v0 = a.modeledSpeedMPS, let v1 = b.modeledSpeedMPS else { continue }
            XCTAssertLessThanOrEqual(v1 * v1 - v0 * v0, 2 * profile.accelerationMPS2 * ds + 0.05)
            XCTAssertLessThanOrEqual(v0 * v0 - v1 * v1, 2 * profile.brakingMPS2 * ds + 0.05)
        }
    }

    func testSpeedNeverExceedsKnownLimit() throws {
        let route = try timedRoute(speedLimit: 10)
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        XCTAssertLessThanOrEqual(result.timeline.legs[0].knots.compactMap(\.modeledSpeedMPS).max() ?? 0, 10.001)
    }

    func testPreservesOriginalVertices() throws {
        let vertices = [
            try testCoordinate(0, 0),
            try testCoordinate(0, 0.01),
            try testCoordinate(0.01, 0.01),
            try testCoordinate(0.01, 0.02)
        ]
        let geometry = try PathGeometry(vertices: vertices)
        let route = testRoute(vertices: vertices, annotations: (0..<3).map {
            testAnnotation(edgeIndex: $0, providerDistance: geometry.cumulativeMeters[$0 + 1] - geometry.cumulativeMeters[$0], duration: 40)
        })
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        let knots = result.timeline.legs[0].knots
        for vertex in vertices {
            XCTAssertTrue(knots.contains { $0.coordinate.latitude == vertex.latitude && $0.coordinate.longitude == vertex.longitude })
        }
    }

    func testShortRouteHasPositiveDuration() throws {
        let vertices = [try testCoordinate(0, 0), try testCoordinate(0, 0.00001)]
        let geometry = try PathGeometry(vertices: vertices)
        let route = testRoute(vertices: vertices, annotations: [testAnnotation(edgeIndex: 0, providerDistance: geometry.totalMeters, duration: 2)])
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        XCTAssertGreaterThan(result.timeline.durationSeconds, 0)
    }

    func testDuplicateVertexDelay() throws {
        let a = try testCoordinate(0, 0)
        let b = try testCoordinate(0, 0.01)
        let edgeLength = a.distance(to: b)
        let route = testRoute(vertices: [a, a, b], annotations: [
            testAnnotation(edgeIndex: 0, providerDistance: 0, duration: 12, speedLimit: nil),
            testAnnotation(edgeIndex: 1, providerDistance: edgeLength, duration: 40)
        ])
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        let knots = result.timeline.legs[0].knots
        let dwells = zip(knots, knots.dropFirst()).filter { first, second in
            first.coordinate == second.coordinate && first.distanceMeters == second.distanceMeters && second.elapsedSeconds - first.elapsedSeconds > 0.001
        }
        XCTAssertEqual(dwells.count, 1)
        XCTAssertEqual((dwells.first?.1.elapsedSeconds ?? 0) - (dwells.first?.0.elapsedSeconds ?? 0), 12, accuracy: 0.001)
    }

    func testMissingTimingFallbackWarning() throws {
        let vertices = try straightVertices(edgeCount: 1)
        let route = testRoute(vertices: vertices, annotations: [testAnnotation(edgeIndex: 0, duration: nil, provenance: .unknown)])
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        XCTAssertTrue(result.warnings.contains(DrivingWarning.missingTimingFallback))
    }

    func testDurationCapAndCancellation() async throws {
        let a = try testCoordinate(0, 0)
        let b = try testCoordinate(0, 0.01)
        let route = testRoute(vertices: [a, a, b], annotations: [
            testAnnotation(edgeIndex: 0, providerDistance: 0, duration: 90_000, speedLimit: nil),
            testAnnotation(edgeIndex: 1, providerDistance: a.distance(to: b), duration: 40)
        ])
        XCTAssertThrowsError(try DrivingCompiler().compile(route: route, profile: VehicleProfile())) {
            XCTAssertEqual($0 as? DrivingError, .responseLimitExceeded)
        }

        let client = FakeHTTPClient(behavior: .failure(ContractError.cancelled))
        let configuration = try MapboxConfiguration(
            credential: "token", approvedHost: "api.mapbox.com", profile: "mapbox/driving-traffic", policy: testPolicy()
        )
        let provider = MapboxRoutingProvider(configuration: configuration, httpClient: client)
        do {
            _ = try await provider.route(RouteRequest(origin: a, destination: b))
            XCTFail("cancellation unexpectedly succeeded")
        } catch {
            XCTAssertEqual(error as? ContractError, .cancelled)
        }
    }

    func testTimeKnotsStrictAndDense() throws {
        let result = try DrivingCompiler().compile(route: timedRoute(), profile: VehicleProfile())
        let knots = result.timeline.legs[0].knots
        for (a, b) in zip(knots, knots.dropFirst()) {
            XCTAssertGreaterThan(b.elapsedSeconds, a.elapsedSeconds)
            if b.distanceMeters > a.distanceMeters {
                XCTAssertLessThanOrEqual(b.elapsedSeconds - a.elapsedSeconds, 0.250001)
            }
        }
    }

    func testEveryBendIncluded() throws {
        try testPreservesOriginalVertices()
    }

    func testEndpointExactlyAtDestination() throws {
        let route = try timedRoute()
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        let last = result.timeline.legs[0].knots.last
        XCTAssertEqual(last?.coordinate, route.vertices.last)
        XCTAssertEqual(last?.distanceMeters, try PathGeometry(vertices: route.vertices).totalMeters)
    }

    func testTimeIntegrationKnownConstantAcceleration() throws {
        let route = try timedRoute(edgeCount: 1, durations: [90], speedLimit: nil, estimatedDuration: 90)
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile(accelerationMPS2: 1.5, brakingMPS2: 2, lateralAccelerationMPS2: 1.5, maximumSpeedMPS: 33.33, fallbackSpeedMPS: 13.89))
        let knots = result.timeline.legs[0].knots
        for (a, b) in zip(knots, knots.dropFirst()) {
            let ds = b.distanceMeters - a.distanceMeters
            let dt = b.elapsedSeconds - a.elapsedSeconds
            guard ds > 0.0001, let v0 = a.modeledSpeedMPS, let v1 = b.modeledSpeedMPS, v0 + v1 > 0 else { continue }
            XCTAssertEqual(dt, 2 * ds / (v0 + v1), accuracy: 0.01)
        }
    }

    func testDwellCountedExactlyOnce() throws {
        try testDuplicateVertexDelay()
    }

    func testNoPositiveDistanceWithZeroDuration() throws {
        let result = try DrivingCompiler().compile(route: timedRoute(), profile: VehicleProfile())
        for (a, b) in zip(result.timeline.legs[0].knots, result.timeline.legs[0].knots.dropFirst()) {
            if b.distanceMeters > a.distanceMeters {
                XCTAssertGreaterThan(b.elapsedSeconds, a.elapsedSeconds)
            }
        }
    }

    func testTotalDurationWarningNotForcedETA() throws {
        let route = try timedRoute(edgeCount: 1, durations: [20], estimatedDuration: 20)
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        XCTAssertNotEqual(result.timeline.durationSeconds, 20)
        XCTAssertTrue(result.warnings.contains(DrivingWarning.durationDiffersFromProviderETA))
    }

    func testDeterministicIdenticalInput() throws {
        let route = try timedRoute()
        let first = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        let second = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        XCTAssertEqual(first, second)
    }

    func testLinearTimeInterpolationErrorIsBounded() throws {
        let result = try DrivingCompiler().compile(route: timedRoute(edgeCount: 1, durations: [90], speedLimit: nil, estimatedDuration: 90), profile: VehicleProfile())
        let knots = result.timeline.legs[0].knots
        for (a, b) in zip(knots, knots.dropFirst()) {
            let dt = b.elapsedSeconds - a.elapsedSeconds
            let ds = b.distanceMeters - a.distanceMeters
            guard dt > 0, ds > 0, let v0 = a.modeledSpeedMPS, let v1 = b.modeledSpeedMPS else { continue }
            let half = dt / 2
            let acceleration = (v1 - v0) / dt
            let exactDistance = v0 * half + 0.5 * acceleration * half * half
            let linearDistance = ds / 2
            XCTAssertLessThan(abs(exactDistance - linearDistance), 0.1)
        }
    }

    func testPartialGridRoundaboutAndParallelSegments() throws {
        let vertices = [
            try testCoordinate(0, 0),
            try testCoordinate(0, 0.0001),
            try testCoordinate(0.0001, 0.0001),
            try testCoordinate(0.0001, 0),
            try testCoordinate(0, 0)
        ]
        let geometry = try PathGeometry(vertices: vertices)
        let route = testRoute(vertices: vertices, annotations: (0..<4).map {
            testAnnotation(edgeIndex: $0, providerDistance: geometry.cumulativeMeters[$0 + 1] - geometry.cumulativeMeters[$0], duration: 10, speedLimit: 30)
        })
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        XCTAssertGreaterThan(result.timeline.durationSeconds, 0)
        for vertex in vertices {
            XCTAssertTrue(result.timeline.legs[0].knots.contains { $0.coordinate == vertex })
        }
    }

    func testAntimeridianTurnUsesShortLongitudeDelta() throws {
        let vertices = [
            try testCoordinate(0, 179.99995),
            try testCoordinate(0, -179.99995),
            try testCoordinate(0.0001, -179.99995)
        ]
        let geometry = try PathGeometry(vertices: vertices)
        let route = testRoute(vertices: vertices, annotations: (0..<2).map {
            testAnnotation(edgeIndex: $0, providerDistance: geometry.cumulativeMeters[$0 + 1] - geometry.cumulativeMeters[$0], duration: 10, speedLimit: 30)
        })
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        XCTAssertGreaterThan(result.timeline.durationSeconds, 0)
        XCTAssertEqual(result.timeline.legs[0].knots.last?.coordinate, vertices.last)
    }

    func testLongSyntheticStressRouteBelowCaps() throws {
        let route = try timedRoute(edgeCount: 40, durations: Array(repeating: 20, count: 40), speedLimit: 30)
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        XCTAssertLessThanOrEqual(result.timeline.legs[0].knots.count, 500_000)
        XCTAssertEqual(result.timeline.legs.count, 1)
    }
}
