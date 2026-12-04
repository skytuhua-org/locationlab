import XCTest
import LocationContracts
@testable import AppModel

@MainActor
final class LifecycleModelTests: XCTestCase {
    private func dependencies(session: FakeSession, routing: FakeRoutingProvider = FakeRoutingProvider()) -> AppDependencies {
        AppDependencies(importer: FakeImporter(), replay: FakeReplayCompiler(), driving: FakeDrivingCompiler(), routing: routing, session: session)
    }

    func testOldAsyncResultCannotReviveStoppedSession() async throws {
        let session = FakeSession()
        let gate = AsyncGate()
        await session.setStartGate(gate)
        await session.setStopOutcome(.unknown)
        let replay = FakeReplayCompiler()
        replay.setRecordedResult(.success(fixtureTimeline()))
        let importer = FakeImporter(result: .success(fixtureDocument()))
        let model = LocationLabModel(
            dependencies: AppDependencies(importer: importer, replay: replay, driving: FakeDrivingCompiler(), routing: FakeRoutingProvider(), session: session),
            executionMode: .preview,
            mode: .gpx
        )
        await model.importGPX(Data("gpx".utf8))
        await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary)
        let startTask = Task { await model.startGPX(playbackRate: 1) }
        for _ in 0..<100 {
            if await session.invocationCounts().start == 1 { break }
            await Task.yield()
        }

        await model.stop()
        await gate.open()
        await startTask.value

        XCTAssertEqual(model.state.session.phase, .unknown)
        XCTAssertEqual(model.state.activeSessionKind, .none)
    }

    func testModeChangeCancelsDraftRequest() async throws {
        let routing = FakeRoutingProvider()
        let gate = AsyncGate()
        await routing.setGate(gate)
        await routing.pushResponse(.success(fixtureRoutePlan()))
        let driving = FakeDrivingCompiler()
        driving.setCompileResult(.success(fixtureDrivingResult()))
        let session = FakeSession()
        let model = LocationLabModel(dependencies: AppDependencies(importer: FakeImporter(), replay: FakeReplayCompiler(), driving: driving, routing: routing, session: session), executionMode: .preview, mode: .drive)
        try model.setRouteEndpoints(originLatitudeText: "37", originLongitudeText: "-122", destinationLatitudeText: "37.001", destinationLongitudeText: "-122")
        let task = Task { await model.calculateRoute() }
        for _ in 0..<100 {
            if await routing.requestCount() == 1 { break }
            await Task.yield()
        }

        model.selectMode(.hold)
        await gate.open()
        await task.value

        XCTAssertNil(model.state.routePlan)
        XCTAssertEqual(driving.compileCalls().count, 0)
    }

    func testOlderOverlappingSnapshotCannotOverwriteNewerRefresh() async {
        let session = FakeSession()
        let gate = AsyncGate()
        await session.setSnapshotGate(gate)
        await session.setSnapshot(SessionSnapshot(phase: .running, generation: 2, isPreviewOnly: true))
        let model = LocationLabModel(dependencies: dependencies(session: session), executionMode: .preview)

        let staleRefresh = Task { await model.refreshSnapshot() }
        var snapshotCalls = 0
        for _ in 0..<100 {
            snapshotCalls = await session.snapshotCallCount()
            if snapshotCalls == 1 { break }
            await Task.yield()
        }
        XCTAssertEqual(snapshotCalls, 1)

        await session.setSnapshot(SessionSnapshot(phase: .paused, generation: 2, isPreviewOnly: true))
        await model.refreshSnapshot()
        XCTAssertEqual(model.state.session.phase, .paused)

        await gate.open()
        await staleRefresh.value

        XCTAssertEqual(model.state.session.phase, .paused)
    }

    func testForegroundReadsSnapshotWithoutAutoResume() async {
        let session = FakeSession()
        await session.setSnapshot(SessionSnapshot(phase: .paused, generation: 4, isPreviewOnly: true))
        let model = LocationLabModel(dependencies: dependencies(session: session), executionMode: .preview)

        await model.refreshSnapshot()

        XCTAssertEqual(model.state.session.phase, .paused)
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.resume, 0)
    }

    func testClearAcknowledgedNotPhysicalObservation() async throws {
        let session = FakeSession()
        await session.setStopOutcome(.serviceAcknowledged)
        let model = LocationLabModel(dependencies: dependencies(session: session), executionMode: .preview)
        try model.setHoldCoordinate(latitudeText: "37", longitudeText: "-122")
        await model.startHold()

        await model.stop()

        XCTAssertEqual(model.state.clearOutcomeMessage, "Simulation clear acknowledged. Physical location not independently verified.")
        XCTAssertNil(model.state.session.lastAcknowledgedCoordinate)
    }

    func testProviderCredentialsNotInUserError() async throws {
        let routing = FakeRoutingProvider()
        await routing.pushResponse(.failure(NSError(domain: "Provider", code: 1, userInfo: [NSLocalizedDescriptionKey: "token secret-token https://example.invalid/private"])))
        let model = LocationLabModel(dependencies: dependencies(session: FakeSession(), routing: routing), executionMode: .preview, mode: .drive)
        try model.setRouteEndpoints(originLatitudeText: "37", originLongitudeText: "-122", destinationLatitudeText: "37.001", destinationLongitudeText: "-122")

        await model.calculateRoute()

        XCTAssertEqual(model.state.errorMessage, AppErrorPresentation.genericFailure)
        XCTAssertFalse(model.state.errorMessage?.contains("secret-token") ?? true)
        XCTAssertFalse(model.state.errorMessage?.contains("https://") ?? true)
    }

    func testStopCancelsRefresh() async throws {
        let session = FakeSession()
        let routing = FakeRoutingProvider()
        let route = fixtureRoutePlan()
        await routing.pushResponse(.success(route))
        await routing.pushResponse(.success(route))
        let driving = FakeDrivingCompiler()
        driving.setCompileResult(.success(fixtureDrivingResult()))
        driving.setRemainingResult(.success(fixtureLeg(duration: 10, startDistance: 3)))
        let clock = ManualMonotonicClock()
        let model = LocationLabModel(
            dependencies: AppDependencies(importer: FakeImporter(), replay: FakeReplayCompiler(), driving: driving, routing: routing, session: session),
            executionMode: .preview,
            mode: .drive,
            trafficRefreshOptIn: true,
            refreshClock: clock
        )
        try model.setRouteEndpoints(originLatitudeText: "37", originLongitudeText: "-122", destinationLatitudeText: "37.001", destinationLongitudeText: "-122")
        await model.calculateRoute()
        model.confirmDrivingStartAtOrigin()
        await model.startDriving()
        for _ in 0..<20 { await Task.yield() }
        await clock.advance(by: 120)
        for _ in 0..<20 { await Task.yield() }
        let countBeforeStop = await routing.requestCount()
        XCTAssertEqual(countBeforeStop, 2)

        await model.stop()
        await clock.advance(by: 240)
        for _ in 0..<20 { await Task.yield() }

        let countAfterStop = await routing.requestCount()
        XCTAssertEqual(countAfterStop, 2)
        XCTAssertEqual(model.refreshCoordinator?.status, .inactive)
    }

    func testRefreshRequiresExplicitOptIn() async throws {
        let session = FakeSession()
        let routing = FakeRoutingProvider()
        let route = fixtureRoutePlan()
        await routing.pushResponse(.success(route))
        let driving = FakeDrivingCompiler()
        driving.setCompileResult(.success(fixtureDrivingResult()))
        driving.setRemainingResult(.success(fixtureLeg(duration: 10, startDistance: 3)))
        let clock = ManualMonotonicClock()
        let model = LocationLabModel(
            dependencies: AppDependencies(importer: FakeImporter(), replay: FakeReplayCompiler(), driving: driving, routing: routing, session: session),
            executionMode: .preview,
            mode: .drive,
            refreshClock: clock
        )
        try model.setRouteEndpoints(originLatitudeText: "37", originLongitudeText: "-122", destinationLatitudeText: "37.001", destinationLongitudeText: "-122")
        await model.calculateRoute()
        model.confirmDrivingStartAtOrigin()
        await model.startDriving()
        await clock.advance(by: 240)
        for _ in 0..<20 { await Task.yield() }

        let count = await routing.requestCount()
        XCTAssertEqual(count, 1)
        XCTAssertEqual(model.refreshCoordinator?.status, .inactive)
    }

    func testOversizeImportRejected() async {
        let importer = FakeImporter(result: .success(fixtureDocument()))
        let model = LocationLabModel(
            dependencies: AppDependencies(importer: importer, replay: FakeReplayCompiler(), driving: FakeDrivingCompiler(), routing: FakeRoutingProvider(), session: FakeSession()),
            executionMode: .preview,
            mode: .gpx
        )

        await model.importGPX(Data(count: LocationLabModel.maximumGPXImportBytes + 1))

        XCTAssertEqual(importer.parseCount(), 0)
        XCTAssertEqual(model.state.errorMessage, "GPX files larger than 25 MiB are not supported.")
        XCTAssertNil(model.state.gpxDocument)
    }
}
