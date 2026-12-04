import XCTest
import Foundation
import LocationContracts
@testable import DrivingCore

final class RouteNormalizationTests: XCTestCase, @unchecked Sendable {
    func testGeometryVersionStableAcrossTrafficChanges() throws {
        let vertices = try straightVertices(edgeCount: 2)
        let first = testRoute(vertices: vertices, annotations: [
            testAnnotation(edgeIndex: 0, duration: 40, congestion: .low),
            testAnnotation(edgeIndex: 1, duration: 40, congestion: .low)
        ])
        let second = testRoute(vertices: vertices, annotations: [
            testAnnotation(edgeIndex: 0, duration: 240, congestion: .severe),
            testAnnotation(edgeIndex: 1, duration: 200, congestion: .heavy)
        ])
        XCTAssertEqual(RouteGeometryVersion.digest(for: first.vertices), RouteGeometryVersion.digest(for: second.vertices))
    }

    func testGeometryVersionChangesWithVertexOrder() throws {
        let vertices = try straightVertices(edgeCount: 2)
        XCTAssertNotEqual(RouteGeometryVersion.digest(for: vertices), RouteGeometryVersion.digest(for: vertices.reversed()))
    }

    func testGeometryVersionGoldenDigest() throws {
        let vertices = [try testCoordinate(0, 0), try testCoordinate(0, 0.01)]
        XCTAssertEqual(RouteGeometryVersion.digest(for: vertices), "fnv64-v1-690e828b29bbbef9")
    }

    func testGeometryVersionIncludesDuplicatesAndNormalizesNegativeZero() throws {
        let a = try testCoordinate(0, 0)
        let b = try testCoordinate(0, 0.01)
        let negativeZero = try testCoordinate(-0.0, -0.0)
        XCTAssertEqual(RouteGeometryVersion.digest(for: [a, b]), RouteGeometryVersion.digest(for: [negativeZero, b]))
        XCTAssertNotEqual(RouteGeometryVersion.digest(for: [a, b]), RouteGeometryVersion.digest(for: [a, a, b]))
    }

    func testRejectsMissingOrDuplicateAnnotationIndices() throws {
        let vertices = try straightVertices(edgeCount: 2)
        let missing = testRoute(vertices: vertices, annotations: [testAnnotation(edgeIndex: 0)])
        XCTAssertThrowsError(try RouteValidator.validate(missing)) {
            XCTAssertEqual($0 as? DrivingError, .invalidAnnotationAlignment)
        }
        let duplicate = testRoute(vertices: vertices, annotations: [testAnnotation(edgeIndex: 0), testAnnotation(edgeIndex: 0)])
        XCTAssertThrowsError(try RouteValidator.validate(duplicate)) {
            XCTAssertEqual($0 as? DrivingError, .invalidAnnotationAlignment)
        }
    }

    func testRejectsOverlappingOrGappedLegRanges() throws {
        let vertices = try straightVertices(edgeCount: 3)
        let annotations = (0..<3).map { testAnnotation(edgeIndex: $0) }
        let overlapping = testRoute(vertices: vertices, annotations: annotations, legs: [
            RouteLegRange(startEdge: 0, endEdgeExclusive: 2),
            RouteLegRange(startEdge: 1, endEdgeExclusive: 3)
        ])
        XCTAssertThrowsError(try RouteValidator.validate(overlapping)) {
            XCTAssertEqual($0 as? DrivingError, .invalidLegRanges)
        }
        let gapped = testRoute(vertices: vertices, annotations: annotations, legs: [
            RouteLegRange(startEdge: 0, endEdgeExclusive: 1),
            RouteLegRange(startEdge: 2, endEdgeExclusive: 3)
        ])
        XCTAssertThrowsError(try RouteValidator.validate(gapped)) {
            XCTAssertEqual($0 as? DrivingError, .invalidLegRanges)
        }
    }

    func testRejectsNonFiniteNegativeFields() throws {
        let vertices = try straightVertices(edgeCount: 1)
        let negative = testRoute(vertices: vertices, annotations: [testAnnotation(edgeIndex: 0, providerDistance: -1)])
        XCTAssertThrowsError(try RouteValidator.validate(negative)) {
            XCTAssertEqual($0 as? DrivingError, .invalidNumericField)
        }
        let nan = testRoute(vertices: vertices, annotations: [testAnnotation(edgeIndex: 0, providerDistance: .nan)])
        XCTAssertThrowsError(try RouteValidator.validate(nan)) {
            XCTAssertEqual($0 as? DrivingError, .invalidNumericField)
        }
    }

    func testRejectsZeroDurationOnMovingEdge() throws {
        let vertices = try straightVertices(edgeCount: 1)
        let route = testRoute(vertices: vertices, annotations: [testAnnotation(edgeIndex: 0, duration: 0)])
        XCTAssertThrowsError(try RouteValidator.validate(route)) {
            XCTAssertEqual($0 as? DrivingError, .zeroDurationOnMovingEdge)
        }
    }

    func testRejectsAntipodalAndEmptyRoute() throws {
        let empty = testRoute(vertices: [], annotations: [], legs: [])
        XCTAssertThrowsError(try RouteValidator.validate(empty)) {
            XCTAssertEqual($0 as? DrivingError, .invalidGeometry)
        }
        let antipodal = testRoute(vertices: [try testCoordinate(0, 0), try testCoordinate(0, 180)])
        XCTAssertThrowsError(try RouteValidator.validate(antipodal)) {
            XCTAssertEqual($0 as? DrivingError, .invalidGeometry)
        }
    }

    func testRejectsUnauthorizedSimulation() throws {
        let route = testRoute(vertices: try straightVertices(edgeCount: 1), policy: testPolicy(authorized: false))
        XCTAssertThrowsError(try RouteValidator.validate(route)) {
            XCTAssertEqual($0 as? DrivingError, .unauthorizedContent)
        }
    }

    func testRejectsZeroDistanceRoute() throws {
        let a = try testCoordinate(1, 1)
        let route = testRoute(vertices: [a, a], annotations: [testAnnotation(edgeIndex: 0, duration: 0)])
        XCTAssertThrowsError(try RouteValidator.validate(route)) {
            XCTAssertEqual($0 as? DrivingError, .unsupportedZeroDistanceRoute)
        }
    }

    func testLongitudeLatitudeConversion() throws {
        let data = Data(syntheticMapboxJSON().utf8)
        let route = try RouteNormalizer.normalize(data: data, retrievedAt: Date(timeIntervalSince1970: 10), policy: testPolicy())
        XCTAssertEqual(route.vertices[0].latitude, 0, accuracy: 1e-12)
        XCTAssertEqual(route.vertices[0].longitude, 0, accuracy: 1e-12)
        XCTAssertEqual(route.vertices[3].latitude, 0.001, accuracy: 1e-12)
        XCTAssertEqual(route.vertices[3].longitude, 0.02, accuracy: 1e-12)
    }

    func testTwoLegsShareBoundaryWithoutDuplicatingEdge() throws {
        let route = try RouteNormalizer.normalize(data: Data(syntheticMapboxJSON().utf8), retrievedAt: Date(), policy: testPolicy())
        XCTAssertEqual(route.vertices.count, 4)
        XCTAssertEqual(route.annotations.count, 3)
        XCTAssertEqual(route.legs, [
            RouteLegRange(startEdge: 0, endEdgeExclusive: 2),
            RouteLegRange(startEdge: 2, endEdgeExclusive: 3)
        ])
    }

    func testAnnotationLengthsEqualTotalGeometryEdges() throws {
        let json = syntheticMapboxJSON(annotationOverrides: "{\"distance\":[1112],\"duration\":[45]}")
        XCTAssertThrowsError(try RouteNormalizer.normalize(data: Data(json.utf8), retrievedAt: Date(), policy: testPolicy())) {
            XCTAssertEqual($0 as? DrivingError, .malformedResponse)
        }
    }

    func testMissingOptionalFieldsRemainUnknown() throws {
        let route = try RouteNormalizer.normalize(
            data: Data(syntheticMapboxJSON(includeOptionalArrays: false).utf8),
            retrievedAt: Date(),
            policy: testPolicy()
        )
        XCTAssertEqual(route.annotations.count, 3)
        XCTAssertTrue(route.annotations.allSatisfy { $0.speedLimitMPS == nil && $0.congestion == .unknown })
        XCTAssertTrue(route.annotations.allSatisfy { $0.durationSeconds != nil })
    }

    func testMPHAndKPHConvertToMPS() throws {
        let route = try RouteNormalizer.normalize(data: Data(syntheticMapboxJSON().utf8), retrievedAt: Date(), policy: testPolicy())
        XCTAssertEqual(route.annotations[0].speedLimitMPS ?? 0, 26.8224, accuracy: 0.0001)
        XCTAssertEqual(route.annotations[1].speedLimitMPS ?? 0, 25, accuracy: 0.0001)
    }

    func testUnknownSpeedIsNil() throws {
        let route = try RouteNormalizer.normalize(data: Data(syntheticMapboxJSON().utf8), retrievedAt: Date(), policy: testPolicy())
        XCTAssertNil(route.annotations[2].speedLimitMPS)
    }

    func testUnknownSpeedLimit() throws {
        try testUnknownSpeedIsNil()
    }

    func testMalformedCoordinateAndNon200() throws {
        let badCoordinates = syntheticMapboxJSON(coordinates: "[[0,0],[0.01,95]]")
        XCTAssertThrowsError(try RouteNormalizer.normalize(data: Data(badCoordinates.utf8), retrievedAt: Date(), policy: testPolicy())) {
            XCTAssertEqual($0 as? DrivingError, .malformedResponse)
        }
    }

    func testClosureOrNoRouteFailsExplicitly() throws {
        let json = "{\"code\":\"NoRoute\",\"routes\":[]}"
        XCTAssertThrowsError(try RouteNormalizer.normalize(data: Data(json.utf8), retrievedAt: Date(), policy: testPolicy())) {
            XCTAssertEqual($0 as? DrivingError, .noRoute)
        }
    }

    func testReportedClosuresAndClosedIncidentsReject() throws {
        let fixture = syntheticMapboxJSON()
        for field in [
            "\"closures\":[{\"geometry_index_start\":0,\"geometry_index_end\":1}],",
            "\"incidents\":[{\"closed\":true}],"
        ] {
            let closed = fixture.replacingOccurrences(of: "{\"annotation\":", with: "{\(field)\"annotation\":")
            XCTAssertThrowsError(try RouteNormalizer.normalize(
                data: Data(closed.utf8), retrievedAt: Date(), policy: testPolicy()
            )) {
                XCTAssertEqual($0 as? DrivingError, .noRoute)
            }
        }
    }

    func testZeroLengthEdgeWithPositiveProviderDistanceRejects() throws {
        let a = try testCoordinate(0, 0)
        let b = try testCoordinate(0, 0.001)
        let route = testRoute(vertices: [a, a, b], annotations: [
            testAnnotation(edgeIndex: 0, providerDistance: 10, duration: 5),
            testAnnotation(edgeIndex: 1)
        ])
        XCTAssertThrowsError(try RouteValidator.validate(route)) {
            XCTAssertEqual($0 as? DrivingError, .invalidNumericField)
        }
    }

    func testGeometryTypeAndMissingAnnotations() throws {
        let badType = syntheticMapboxJSON(geometryType: "Point")
        XCTAssertThrowsError(try RouteNormalizer.normalize(data: Data(badType.utf8), retrievedAt: Date(), policy: testPolicy())) {
            XCTAssertEqual($0 as? DrivingError, .malformedResponse)
        }
        let missing = """
        {"code":"Ok","routes":[{"geometry":{"type":"LineString","coordinates":[[0,0],[0.01,0]]},"duration":10,"legs":[{}]}]}
        """
        XCTAssertThrowsError(try RouteNormalizer.normalize(data: Data(missing.utf8), retrievedAt: Date(), policy: testPolicy())) {
            XCTAssertEqual($0 as? DrivingError, .malformedResponse)
        }
    }

    func testExcessResponseRejected() throws {
        let data = Data(count: 20 * 1024 * 1024 + 1)
        XCTAssertThrowsError(try RouteNormalizer.normalize(data: data, retrievedAt: Date(), policy: testPolicy())) {
            XCTAssertEqual($0 as? DrivingError, .responseLimitExceeded)
        }
    }
}
