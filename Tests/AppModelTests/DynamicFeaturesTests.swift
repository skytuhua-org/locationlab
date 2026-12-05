import XCTest
import LocationContracts
import DrivingCore
import ReplayCore
import DeviceRuntime
@testable import AppModel

@MainActor
final class DynamicFeaturesTests: XCTestCase {
    private struct StubRoutingProvider: RoutingProvider {
        func route(_ request: RouteRequest) async throws -> RoutePlan {
            let mid = request.origin.interpolated(to: request.destination, fraction: 0.5)
            let vertices = [request.origin, mid, request.destination]
            let d1 = vertices[0].distance(to: vertices[1])
            let d2 = vertices[1].distance(to: vertices[2])
            let annotations = [
                SegmentAnnotation(edgeIndex: 0, providerDistanceMeters: d1, durationSeconds: max(d1 / 12, 1), speedLimitMPS: 15, congestion: .low, provenance: .modeled),
                SegmentAnnotation(edgeIndex: 1, providerDistanceMeters: d2, durationSeconds: max(d2 / 12, 1), speedLimitMPS: 15, congestion: .low, provenance: .modeled)
            ]
            return RoutePlan(
                geometryVersion: RouteGeometryVersion.digest(for: vertices),
                vertices: vertices,
                legs: [RouteLegRange(startEdge: 0, endEdgeExclusive: 2)],
                annotations: annotations,
                retrievedAt: Date(),
                estimatedDurationSeconds: annotations.reduce(0) { $0 + ($1.durationSeconds ?? 0) },
                policy: RouteContentPolicy(simulationAuthorized: true, attribution: "stub")
            )
        }
    }

    private func makeModel() -> LocationLabModel {
        let clock = ContinuousMonotonicClock()
        let session = SessionRunner(clock: clock, backend: PreviewBackend())
        return LocationLabModel(
            dependencies: AppDependencies(
                importer: GPXImporter(),
                replay: RecordedTrackCompiler(),
                driving: DrivingCompiler(),
                routing: StubRoutingProvider(),
                session: session
            ),
            executionMode: .preview,
            routingEnabled: true,
            routingIsSynthetic: true,
            initialTrafficPresentation: .unavailable,
            refreshClock: clock
        )
    }

    func testStartDrivingWithSpeedMultiplierScalesTimelineDuration() async throws {
        let model = makeModel()
        model.selectMode(.drive)
        try model.setRouteEndpoints(
            originLatitudeText: "37.7700",
            originLongitudeText: "-122.4200",
            destinationLatitudeText: "37.7750",
            destinationLongitudeText: "-122.4200"
        )
        await model.calculateRoute()
        let baseDuration = try XCTUnwrap(model.state.drivingResult?.timeline.durationSeconds)

        await model.startDriving(speedMultiplier: 2.0)

        XCTAssertEqual(model.state.activePlaybackRate, 2.0)
        let scaledDuration = try XCTUnwrap(model.state.activeTimeline?.durationSeconds)
        XCTAssertEqual(scaledDuration, baseDuration / 2.0, accuracy: 0.2)
        await model.stop()
    }

    func testStartGPXWithDriveToStartAndDriveBackStitchesThreeLegs() async throws {
        let model = makeModel()
        model.selectMode(.gpx)
        let gpx = Data("""
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" creator="test">
          <trk><name>Test</name>
            <trkseg>
              <trkpt lat="37.7750" lon="-122.4200"><time>2024-01-01T00:00:00Z</time></trkpt>
              <trkpt lat="37.7780" lon="-122.4200"><time>2024-01-01T00:00:30Z</time></trkpt>
            </trkseg>
          </trk>
        </gpx>
        """.utf8)
        await model.importGPX(gpx)
        await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary)

        let startDot = try Coordinate(latitude: 37.7700, longitude: -122.4200)
        await model.startGPX(
            playbackRate: 2.0,
            driveToStartFrom: startDot,
            returnTarget: .coordinate(startDot)
        )

        let timeline = try XCTUnwrap(model.state.activeTimeline)
        XCTAssertEqual(timeline.legs.count, 1, "Expected approach + GPX + return merged into one seamless leg")
        XCTAssertFalse(model.state.gpxApproachRoute.isEmpty)
        XCTAssertFalse(model.state.gpxReturnRoute.isEmpty)
        XCTAssertEqual(model.state.activePlaybackRate, 2.0)
        XCTAssertEqual(timeline.legs.first?.knots.first?.coordinate, startDot)
        XCTAssertEqual(timeline.legs.last?.knots.last?.coordinate, startDot)
        XCTAssertGreaterThan(timeline.durationSeconds, 30, "Merged timeline should include approach + GPX + return durations")
        await model.stop()
    }

    func testDriveBackToOriginalLocationRoutesFromCurrentHoldToOrigin() async throws {
        let model = makeModel()
        let home = try Coordinate(latitude: 37.7700, longitude: -122.4200)
        let away = try Coordinate(latitude: 37.7760, longitude: -122.4200)
        model.recordOriginalTrueCoordinate(home)
        try model.setHoldCoordinate(latitudeText: "\(away.latitude)", longitudeText: "\(away.longitude)")
        await model.startHold()
        XCTAssertEqual(model.state.session.phase, .holding)

        await model.driveBackToOriginalLocation()

        XCTAssertTrue(model.state.isDrivingBackToOrigin)
        XCTAssertEqual(model.state.activeSessionKind, .driving)
        XCTAssertEqual(model.state.activeTimeline?.legs.first?.knots.first?.coordinate, away)
        XCTAssertEqual(model.state.activeTimeline?.legs.last?.knots.last?.coordinate, home)
        XCTAssertFalse(model.state.gpxReturnRoute.isEmpty)
        await model.stop()
        XCTAssertFalse(model.state.isDrivingBackToOrigin)
    }
}
