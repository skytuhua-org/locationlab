import XCTest
import Foundation
import LocationContracts
@testable import DrivingCore

final class DrivingExecutionRegressionTests: XCTestCase, @unchecked Sendable {
    func testInvalidFirstAlternativeIsNotSilentlySkipped() throws {
        let valid = syntheticMapboxJSON()
        let invalidFirst = valid.replacingOccurrences(
            of: "\"routes\":[{",
            with: "\"routes\":[{\"geometry\":{\"type\":\"Point\",\"coordinates\":[]},\"duration\":1,\"legs\":[]},{"
        )
        XCTAssertThrowsError(try RouteNormalizer.normalize(data: Data(invalidFirst.utf8), retrievedAt: Date(), policy: testPolicy())) {
            XCTAssertEqual($0 as? DrivingError, .malformedResponse)
        }
    }

    func testDistanceMismatchUsesGeometricPace() throws {
        let origin = try testCoordinate(0, 0)
        let destination = try testCoordinate(0, 0.00089875) // about 100 m
        let geometry = try PathGeometry(vertices: [origin, destination])
        let route = testRoute(vertices: [origin, destination], annotations: [
            testAnnotation(edgeIndex: 0, providerDistance: geometry.totalMeters * 2, duration: 10, speedLimit: 40)
        ])
        let plan = try SpeedPlanner.plan(route: route, profile: VehicleProfile())
        XCTAssertTrue(plan.warnings.contains(DrivingWarning.providerDistanceMismatch))
        XCTAssertLessThan(plan.speeds.max() ?? .infinity, 11)
    }

    func testKnownAccelerationCell() throws {
        let origin = try testCoordinate(0, 0)
        let destination = try testCoordinate(0, 0.000027)
        let geometry = try PathGeometry(vertices: [origin, destination])
        XCTAssertEqual(geometry.totalMeters, 3, accuracy: 0.05)
        let nodes = [
            MotionNode(distance: 0, coordinate: origin, isOriginalVertex: true, dwellDurations: []),
            MotionNode(distance: 3, coordinate: geometry.coordinate(at: 3), isOriginalVertex: false, dwellDurations: [])
        ]
        let leg = try DrivingTimelineBuilder.build(
            plan: SpeedPlan(nodes: nodes, speeds: [0, 3], warnings: []),
            geometry: geometry
        )
        let midpoint = try XCTUnwrap(leg.knots.first { abs($0.elapsedSeconds - 1) < 0.000001 })
        XCTAssertEqual(midpoint.distanceMeters, 0.75, accuracy: 0.000001)
        XCTAssertEqual(midpoint.modeledSpeedMPS ?? -1, 1.5, accuracy: 0.000001)
        XCTAssertEqual(leg.knots.last?.elapsedSeconds ?? -1, 2, accuracy: 0.000001)
    }

    func testSuffixDeceleratesInsteadOfResetting() throws {
        let origin = try testCoordinate(0, 0)
        let destination = try testCoordinate(0, 0.002)
        let geometry = try PathGeometry(vertices: [origin, destination])
        let remaining = 100.0
        let anchorDistance = geometry.totalMeters - remaining
        let duration = geometry.totalMeters / 5
        let route = testRoute(vertices: [origin, destination], annotations: [
            testAnnotation(edgeIndex: 0, providerDistance: geometry.totalMeters, duration: duration, speedLimit: 40)
        ])
        let anchor = PlaybackFrame(
            elapsedSeconds: 0,
            coordinate: geometry.coordinate(at: anchorDistance),
            distanceMeters: anchorDistance,
            modeledSpeedMPS: 20,
            modeledCourseDegrees: 90
        )
        let profile = try VehicleProfile(accelerationMPS2: 3, brakingMPS2: 2, lateralAccelerationMPS2: 10, maximumSpeedMPS: 40, fallbackSpeedMPS: 10)
        let plan = try SpeedPlanner.planRemaining(route: route, profile: profile, anchor: anchor)
        XCTAssertGreaterThanOrEqual(plan.speeds[1], sqrt(380) - 0.000001)
    }

    func testShortSpanBetweenStopsGetsInteriorNode() throws {
        let a = try testCoordinate(0, 0)
        let b = try testCoordinate(0, 0.00001)
        let edgeLength = a.distance(to: b)
        let route = testRoute(vertices: [a, a, b], annotations: [
            testAnnotation(edgeIndex: 0, providerDistance: 0, duration: 5, speedLimit: nil),
            testAnnotation(edgeIndex: 1, providerDistance: edgeLength, duration: 2, speedLimit: 30)
        ])
        let plan = try SpeedPlanner.plan(route: route, profile: VehicleProfile())
        XCTAssertGreaterThan(plan.speeds.count, 2)
        XCTAssertTrue(plan.speeds.dropFirst().dropLast().contains { $0 > 0 })
        let leg = try DrivingTimelineBuilder.build(plan: plan, geometry: PathGeometry(vertices: route.vertices))
        XCTAssertGreaterThan(leg.durationSeconds, 5)
    }

    func testResponseCapAppliedBeforeFullAccumulation() async throws {
        let cap = 16
        let stream = TrackingByteStream(totalBytes: cap + 100)
        await assertAsyncThrows({
            _ = try await collectBoundedBytes(stream, maximumResponseBytes: cap)
        }) {
            XCTAssertEqual($0 as? DrivingError, .responseLimitExceeded)
        }
        XCTAssertEqual(stream.producedBytes, cap + 1)
    }

    func testRedirectNeverForwardsCredential() throws {
        let delegate = NoRedirectDelegate()
        let original = try XCTUnwrap(URL(string: "https://api.mapbox.com/directions?access_token=secret"))
        let redirected = try XCTUnwrap(URL(string: "https://evil.example/"))
        let task = URLSession.shared.dataTask(with: original)
        defer { task.cancel() }
        let response = try XCTUnwrap(HTTPURLResponse(url: original, statusCode: 302, httpVersion: nil, headerFields: ["Location": redirected.absoluteString]))
        var completionCalled = false
        delegate.urlSession(
            URLSession.shared,
            task: task,
            willPerformHTTPRedirection: response,
            newRequest: URLRequest(url: redirected)
        ) { forwarded in
            completionCalled = true
            XCTAssertNil(forwarded)
        }
        XCTAssertTrue(completionCalled)
    }

    func testCancellationStopsLongGridBuild() async throws {
        let vertices = try straightVertices(edgeCount: 120, edgeDegrees: 0.0005)
        let geometry = try PathGeometry(vertices: vertices)
        let route = testRoute(vertices: vertices, annotations: (0..<120).map {
            testAnnotation(edgeIndex: $0, providerDistance: geometry.cumulativeMeters[$0 + 1] - geometry.cumulativeMeters[$0], duration: 10)
        })
        let task = Task {
            try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        }
        task.cancel()
        do {
            _ = try await task.value
            XCTFail("cancellation unexpectedly succeeded")
        } catch {
            XCTAssertEqual(error as? DrivingError, .cancelled)
        }
    }

    func testUnexpectedProfileCannotReceiveToken() {
        XCTAssertThrowsError(try MapboxConfiguration(
            credential: "test-only", approvedHost: "api.mapbox.com", profile: "mapbox/walking", policy: testPolicy()
        )) {
            XCTAssertEqual($0 as? DrivingError, .invalidRequest)
        }
    }

    func testMisalignedOptionalAnnotationArraysReject() {
        let cases = [
            "{\"distance\":[1112,1112],\"duration\":[45,240],\"speed\":[24.7],\"congestion\":[\"low\",\"severe\"],\"maxspeed\":[{\"speed\":60,\"unit\":\"mph\"},{\"speed\":90,\"unit\":\"km/h\"}]}",
            "{\"distance\":[1112,1112],\"duration\":[45,240],\"speed\":[24.7,4.6],\"congestion\":[\"low\"],\"maxspeed\":[{\"speed\":60,\"unit\":\"mph\"},{\"speed\":90,\"unit\":\"km/h\"}]}",
            "{\"distance\":[1112,1112],\"duration\":[45,240],\"speed\":[24.7,4.6],\"congestion\":[\"low\",\"severe\"],\"maxspeed\":[{\"speed\":60,\"unit\":\"mph\"}]}"
        ]
        for annotation in cases {
            let json = syntheticMapboxJSON(annotationOverrides: annotation)
            XCTAssertThrowsError(try RouteNormalizer.normalize(data: Data(json.utf8), retrievedAt: Date(), policy: testPolicy())) {
                XCTAssertEqual($0 as? DrivingError, .malformedResponse)
            }
        }
    }

    func testAnyReportedIncidentRejectsUntilSupported() {
        let fixture = syntheticMapboxJSON()
        let withOpenIncident = fixture.replacingOccurrences(
            of: "{\"annotation\":",
            with: "{\"incidents\":[{\"closed\":false}],\"annotation\":"
        )
        XCTAssertThrowsError(try RouteNormalizer.normalize(
            data: Data(withOpenIncident.utf8), retrievedAt: Date(), policy: testPolicy()
        )) {
            XCTAssertEqual($0 as? DrivingError, .noRoute)
        }
    }

    func testNormalizedZeroLengthEdgeCompilesSingleDwell() throws {
        let json = """
        {"code":"Ok","routes":[{"geometry":{"type":"LineString","coordinates":[[0,0],[0,0],[0.001,0]]},"duration":45,"legs":[{"annotation":{"distance":[0,111.2],"duration":[5,40],"speed":[0,2.8],"congestion":["unknown","low"],"maxspeed":[{"unknown":true},{"speed":30,"unit":"km/h"}]}}]}]}
        """
        let route = try RouteNormalizer.normalize(data: Data(json.utf8), retrievedAt: Date(), policy: testPolicy())
        XCTAssertEqual(route.annotations.count, 2)
        let result = try DrivingCompiler().compile(route: route, profile: VehicleProfile())
        let knots = result.timeline.legs[0].knots
        let dwells = zip(knots, knots.dropFirst()).filter { first, second in
            first.coordinate == second.coordinate && first.distanceMeters == second.distanceMeters && second.elapsedSeconds - first.elapsedSeconds > 0.001
        }
        XCTAssertEqual(dwells.count, 1)
        XCTAssertEqual((dwells.first?.1.elapsedSeconds ?? 0) - (dwells.first?.0.elapsedSeconds ?? 0), 5, accuracy: 0.001)
    }

    func testFixtureFilePreservesOrderingProvenanceAndStableIdentity() throws {
        let testFile = URL(fileURLWithPath: #filePath)
        let root = testFile.deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let data = try Data(contentsOf: root.appendingPathComponent("Fixtures/Routes/mapbox-like-synthetic.json"))
        let route = try RouteNormalizer.normalize(data: data, retrievedAt: Date(timeIntervalSince1970: 10), policy: testPolicy())
        XCTAssertEqual(route.vertices.map(\.longitude), [0, 0.01, 0.02, 0.02])
        XCTAssertEqual(route.vertices.map(\.latitude), [0, 0, 0, 0.001])
        XCTAssertEqual(route.geometryVersion, RouteGeometryVersion.digest(for: route.vertices))
        XCTAssertTrue(route.annotations.allSatisfy { $0.provenance == .estimatedTraffic })
        XCTAssertEqual(route.annotations.map(\.congestion), [.low, .severe, .moderate])
    }
}

// Test-only single-consumer byte counter; unchecked Sendable is scoped to this synchronous test fixture.
private final class TrackingByteStream: AsyncSequence, @unchecked Sendable {
    typealias Element = UInt8
    private let totalBytes: Int
    private var produced = 0

    init(totalBytes: Int) {
        self.totalBytes = totalBytes
    }

    var producedBytes: Int { produced }

    func recordProduced() {
        produced += 1
    }

    func makeAsyncIterator() -> AsyncIterator {
        AsyncIterator(stream: self)
    }

    struct AsyncIterator: AsyncIteratorProtocol {
        let stream: TrackingByteStream
        var index = 0

        mutating func next() async -> UInt8? {
            guard index < stream.totalBytes else { return nil }
            index += 1
            stream.recordProduced()
            return 0
        }
    }
}
