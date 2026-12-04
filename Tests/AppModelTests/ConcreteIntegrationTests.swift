import Foundation
import XCTest
import LocationContracts
import ReplayCore
import DrivingCore
import DeviceRuntime
@testable import AppModel

@MainActor
final class ConcreteIntegrationTests: XCTestCase {
    func testImportedGPXUsesRealCompilerAndRuntime() async throws {
        let backend = PreviewBackend()
        let session = SessionRunner(clock: ContinuousMonotonicClock(), backend: backend)
        let model = LocationLabModel(dependencies: AppDependencies(
            importer: GPXImporter(), replay: RecordedTrackCompiler(),
            driving: DrivingCompiler(), routing: UnavailableRoutingProvider(), session: session
        ), executionMode: .preview, mode: .gpx)
        let xml = """
        <gpx version="1.1" creator="integration" xmlns="http://www.topografix.com/GPX/1/1">
        <trk><trkseg>
        <trkpt lat="37" lon="-122"><time>2026-01-01T00:00:00Z</time></trkpt>
        <trkpt lat="37.0001" lon="-122"><time>2026-01-01T00:01:00Z</time></trkpt>
        </trkseg></trk>
        </gpx>
        """
        await model.importGPX(Data(xml.utf8))
        XCTAssertEqual(model.state.gpxDocument?.tracks.count, 1)
        await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(model.state.compiledGPXTimeline?.durationSeconds, 60)
        await model.startGPX(playbackRate: 1)
        XCTAssertEqual(model.state.session.phase, .running)
        XCTAssertTrue(model.state.session.isPreviewOnly)
        XCTAssertNil(model.state.session.lastAcknowledgedCoordinate)
        await model.pause()
        XCTAssertEqual(model.state.session.phase, .paused)
        await model.resume()
        XCTAssertEqual(model.state.session.phase, .running)
        await model.stop()
        XCTAssertEqual(model.state.session.phase, .stopped)
        let coordinate = await backend.previewCoordinate()
        XCTAssertNil(coordinate)
    }

    func testActualRuntimeAndDrivingCompilerThroughModel() async throws {
        let route = fixtureRoutePlan()
        let provider = FakeRoutingProvider()
        await provider.pushResponse(.success(route))
        let session = SessionRunner(clock: ContinuousMonotonicClock(), backend: PreviewBackend())
        let model = LocationLabModel(dependencies: AppDependencies(
            importer: GPXImporter(), replay: RecordedTrackCompiler(),
            driving: DrivingCompiler(), routing: provider, session: session
        ), executionMode: .preview, mode: .drive)
        try model.setRouteEndpoints(originLatitudeText: "37", originLongitudeText: "-122",
                                    destinationLatitudeText: "37.001", destinationLongitudeText: "-122")
        await model.calculateRoute()
        XCTAssertNotNil(model.state.drivingResult, model.state.errorMessage ?? "")
        model.confirmDrivingStartAtOrigin()
        await model.startDriving()
        XCTAssertEqual(model.state.session.phase, .running)
        XCTAssertEqual(model.state.activeSessionKind, .driving)
        XCTAssertNotNil(model.state.activeTimeline)
        await model.stop()
        XCTAssertEqual(model.state.session.phase, .stopped)
    }
}
