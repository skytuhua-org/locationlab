import XCTest
import LocationContracts
import ReplayCore
@testable import AppModel

@MainActor
final class GPXModelTests: XCTestCase {
    private func makeModel(
        session: FakeSession = FakeSession(),
        importer: FakeImporter,
        replay: FakeReplayCompiler = FakeReplayCompiler(),
        routing: FakeRoutingProvider = FakeRoutingProvider()
    ) -> LocationLabModel {
        LocationLabModel(
            dependencies: AppDependencies(importer: importer, replay: replay, driving: FakeDrivingCompiler(), routing: routing, session: session),
            executionMode: .preview,
            mode: .gpx
        )
    }

    func testImportDoesNotStartPlayback() async {
        let session = FakeSession()
        let document = fixtureDocument()
        let importer = FakeImporter(result: .success(document))
        let model = makeModel(session: session, importer: importer)

        await model.importGPX(Data("gpx".utf8))

        XCTAssertEqual(model.state.gpxDocument, document)
        XCTAssertFalse(model.state.isImportingGPX)
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.start, 0)
        XCTAssertEqual(model.state.activeSessionKind, .none)
    }

    func testMultipleTracksRequireChoice() async {
        let session = FakeSession()
        let importer = FakeImporter(result: .success(fixtureDocument(trackCount: 2)))
        let replay = FakeReplayCompiler()
        replay.setRecordedResult(.success(fixtureTimeline(source: .recordedGPX)))
        let model = makeModel(session: session, importer: importer, replay: replay)

        await model.importGPX(Data("gpx".utf8))
        XCTAssertNil(model.state.selectedGPXTrackIndex)
        await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(replay.recordedCalls().count, 0)
        XCTAssertNotNil(model.state.errorMessage)

        model.selectTrack(index: 1)
        await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(replay.recordedCalls().count, 1)
        XCTAssertEqual(replay.recordedCalls().first?.track.name, "Track 1")
    }

    func testWaypointsAreHoldOnly() async {
        let waypoint = GPXPoint(coordinate: fixtureCoordinate(40, -70))
        let importer = FakeImporter(result: .success(fixtureDocument(waypoints: [waypoint])))
        let session = FakeSession()
        let model = makeModel(session: session, importer: importer)
        await model.importGPX(Data("gpx".utf8))

        model.selectWaypoint(index: 0)

        XCTAssertEqual(model.state.mode, .hold)
        XCTAssertEqual(model.state.holdCoordinate, waypoint.coordinate)
        XCTAssertEqual(model.state.activeSessionKind, .none)
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.start, 0)
        XCTAssertEqual(counts.hold, 0)
    }

    func testRecordedAndGeneratedModesDistinct() async {
        let importer = FakeImporter(result: .success(fixtureDocument()))
        let replay = FakeReplayCompiler()
        replay.setRecordedResult(.success(fixtureTimeline(source: .recordedGPX)))
        replay.setDynamicResult(.success(fixtureTimeline(source: .generatedGPX)))
        let model = makeModel(importer: importer, replay: replay)
        await model.importGPX(Data("gpx".utf8))
        model.selectTrack(index: 0)

        await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(model.state.compiledGPXTimeline?.source, .recordedGPX)
        XCTAssertEqual(replay.recordedCalls().count, 1)
        XCTAssertEqual(replay.dynamicCalls().count, 0)

        await model.compileGPX(mode: .dynamicSpeed(maximumMetersPerSecond: 5), gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(model.state.compiledGPXTimeline?.source, .generatedGPX)
        XCTAssertEqual(replay.dynamicCalls().count, 1)
        XCTAssertEqual(replay.dynamicCalls().first?.speed, 5)
    }

    func testMissingTimestampErrorOffersGeneratedMode() async {
        let importer = FakeImporter(result: .success(fixtureDocument(timed: false, diagnostics: [ImportDiagnostic(code: .missingTimestamp, trackIndex: 0)])))
        let replay = FakeReplayCompiler()
        replay.setRecordedResult(.failure(ContractError.invalidInput))
        replay.setDynamicResult(.success(fixtureTimeline(source: .generatedGPX)))
        let model = makeModel(importer: importer, replay: replay)
        await model.importGPX(Data("gpx".utf8))
        model.selectTrack(index: 0)

        await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary)

        XCTAssertTrue(model.state.canUseGeneratedTiming)
        XCTAssertEqual(model.state.errorMessage, "Recorded timing is unavailable. Choose geometry-dependent generated timing instead.")
        XCTAssertNil(model.state.compiledGPXTimeline)

        await model.compileGPX(mode: .dynamicSpeed(maximumMetersPerSecond: 4), gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(model.state.compiledGPXTimeline?.source, .generatedGPX)
    }

    func testBoundaryRequiresExplicitConfirm() async {
        let session = FakeSession()
        let importer = FakeImporter(result: .success(fixtureDocument(segmentCount: 2)))
        let replay = FakeReplayCompiler()
        let twoLegs = [fixtureLeg(duration: 10), fixtureLeg(duration: 10, gap: 300, startDistance: 100)]
        replay.setRecordedResult(.success(fixtureTimeline(source: .recordedGPX, legs: twoLegs)))
        let model = makeModel(session: session, importer: importer, replay: replay)
        await model.importGPX(Data("gpx".utf8))
        model.selectTrack(index: 0)
        await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary)
        await model.startGPX(playbackRate: 1)
        await session.setSnapshot(SessionSnapshot(phase: .awaitingBoundaryConfirmation, generation: 1, legIndex: 0, legElapsedSeconds: 10, isPreviewOnly: true))

        await model.refreshSnapshot()

        var counts = await session.invocationCounts()
        XCTAssertEqual(counts.confirm, 0)
        XCTAssertEqual(model.state.session.phase, .awaitingBoundaryConfirmation)

        await model.confirmNextLeg()
        counts = await session.invocationCounts()
        XCTAssertEqual(counts.confirm, 1)
    }

    func testStrictReplayMakesZeroRoutingCalls() async {
        let session = FakeSession()
        let routing = FakeRoutingProvider()
        let importer = FakeImporter(result: .success(fixtureDocument()))
        let replay = FakeReplayCompiler()
        replay.setRecordedResult(.success(fixtureTimeline(source: .recordedGPX)))
        let model = makeModel(session: session, importer: importer, replay: replay, routing: routing)
        await model.importGPX(Data("gpx".utf8))
        model.selectTrack(index: 0)
        await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary)

        await model.startGPX(playbackRate: 1)

        let routingCount = await routing.requestCount()
        XCTAssertEqual(routingCount, 0)
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.start, 1)
        XCTAssertEqual(model.state.activeSessionKind, .gpx)
    }

    func testStaleImportResultDiscarded() async {
        let importer = FakeImporter(result: .success(fixtureDocument(trackCount: 1)))
        let gate = BlockingGate()
        importer.setGate(gate)
        let model = makeModel(importer: importer)

        let firstTask = Task { await model.importGPX(Data("stale".utf8)) }
        for _ in 0..<100 where importer.parseCount() == 0 { await Task.yield() }
        XCTAssertEqual(importer.parseCount(), 1)

        importer.setGate(nil)
        let secondDocument = fixtureDocument(trackCount: 2)
        importer.setResult(.success(secondDocument))
        await model.importGPX(Data("fresh".utf8))
        gate.open()
        await firstTask.value

        XCTAssertEqual(model.state.gpxDocument, secondDocument)
        XCTAssertEqual(model.state.gpxDocument?.tracks.count, 2)
    }

    func testImportCancellationLeavesPreviousValidDraft() async {
        let original = fixtureDocument(trackCount: 1)
        let importer = FakeImporter(result: .success(original))
        let model = makeModel(importer: importer)
        await model.importGPX(Data("original".utf8))
        XCTAssertEqual(model.state.gpxDocument, original)

        let gate = BlockingGate()
        importer.setGate(gate)
        importer.setResult(.success(fixtureDocument(trackCount: 2)))
        let cancelledTask = Task { await model.importGPX(Data("cancelled".utf8)) }
        for _ in 0..<100 where importer.parseCount() == 1 { await Task.yield() }
        XCTAssertEqual(importer.parseCount(), 2)

        await model.stop()
        gate.open()
        await cancelledTask.value

        XCTAssertEqual(model.state.gpxDocument, original)
        XCTAssertNil(model.state.errorMessage)
    }

    func testParentCancellationDoesNotPublishCompiledGPX() async {
        let importer = FakeImporter(result: .success(fixtureDocument()))
        let replay = FakeReplayCompiler()
        let gate = BlockingGate()
        replay.setGate(gate)
        replay.setRecordedResult(.success(fixtureTimeline(source: .recordedGPX)))
        let model = makeModel(importer: importer, replay: replay)
        await model.importGPX(Data("gpx".utf8))
        model.selectTrack(index: 0)

        let task = Task { await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary) }
        for _ in 0..<100 where replay.recordedCalls().isEmpty { await Task.yield() }
        XCTAssertEqual(replay.recordedCalls().count, 1)

        task.cancel()
        gate.open()
        await task.value

        XCTAssertNil(model.state.compiledGPXTimeline)
        XCTAssertFalse(model.state.isCompilingGPX)
    }

    func testDraftChangeInvalidatesCompiledTimeline() async {
        let importer = FakeImporter(result: .success(fixtureDocument(trackCount: 2)))
        let replay = FakeReplayCompiler()
        let gate = BlockingGate()
        replay.setGate(gate)
        replay.setRecordedResult(.success(fixtureTimeline(source: .recordedGPX)))
        let model = makeModel(importer: importer, replay: replay)
        await model.importGPX(Data("gpx".utf8))
        model.selectTrack(index: 0)

        let compileTask = Task { await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary) }
        for _ in 0..<100 where replay.recordedCalls().isEmpty { await Task.yield() }
        XCTAssertEqual(replay.recordedCalls().count, 1)

        model.selectTrack(index: 1)
        gate.open()
        await compileTask.value

        XCTAssertNil(model.state.compiledGPXTimeline)
        XCTAssertFalse(model.state.isCompilingGPX)
    }

    func testLongUntimedImportOffersGeneratedMode() async {
        let pointCount = 1_200
        let points = (0..<pointCount).map { index in
            "<trkpt lat=\"\(37.0 + Double(index) * 0.000001)\" lon=\"-122\"/>"
        }.joined(separator: "\n")
        let data = Data("""
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" creator="test" xmlns="http://www.topografix.com/GPX/1/1"><trk><name>Long untimed</name><trkseg>
        \(points)
        </trkseg></trk></gpx>
        """.utf8)
        let session = FakeSession()
        let model = LocationLabModel(
            dependencies: AppDependencies(
                importer: GPXImporter(),
                replay: RecordedTrackCompiler(),
                driving: FakeDrivingCompiler(),
                routing: FakeRoutingProvider(),
                session: session
            ),
            executionMode: .preview,
            mode: .gpx
        )

        await model.importGPX(data)
        XCTAssertEqual(model.state.gpxDocument?.tracks.count, 1)
        XCTAssertTrue(model.state.canUseGeneratedTiming)

        await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary)
        XCTAssertTrue(model.state.canUseGeneratedTiming)
        XCTAssertNil(model.state.compiledGPXTimeline)

        await model.compileGPX(mode: .dynamicSpeed(maximumMetersPerSecond: 4), gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(model.state.compiledGPXTimeline?.source, .generatedGPX)
        XCTAssertEqual(model.state.compiledGPXTimeline?.legs.first?.knots.count, pointCount)
    }

    func testParentCancellationDoesNotPublishImport() async {
        let importer = FakeImporter(result: .success(fixtureDocument(trackCount: 2)))
        let gate = BlockingGate()
        importer.setGate(gate)
        let model = makeModel(importer: importer)

        let task = Task { await model.importGPX(Data("cancelled".utf8)) }
        for _ in 0..<100 where importer.parseCount() == 0 { await Task.yield() }
        XCTAssertEqual(importer.parseCount(), 1)

        task.cancel()
        gate.open()
        await task.value

        XCTAssertNil(model.state.gpxDocument)
        XCTAssertFalse(model.state.isImportingGPX)
    }

    func testInvalidSpeedRejected() async {
        let session = FakeSession()
        let importer = FakeImporter(result: .success(fixtureDocument()))
        let replay = FakeReplayCompiler()
        replay.setDynamicResult(.success(fixtureTimeline(source: .generatedGPX)))
        let model = makeModel(session: session, importer: importer, replay: replay)
        await model.importGPX(Data("gpx".utf8))
        model.selectTrack(index: 0)

        await model.compileGPX(mode: .dynamicSpeed(maximumMetersPerSecond: 0), gapPolicy: .pauseAtBoundary)
        XCTAssertEqual(replay.dynamicCalls().count, 0)
        XCTAssertNotNil(model.state.errorMessage)

        await model.compileGPX(mode: .dynamicSpeed(maximumMetersPerSecond: 5), gapPolicy: .pauseAtBoundary)
        await model.startGPX(playbackRate: 0)
        var counts = await session.invocationCounts()
        XCTAssertEqual(counts.start, 0)

        await model.startGPX(playbackRate: 4)
        counts = await session.invocationCounts()
        XCTAssertEqual(counts.start, 1)
    }
}
