import XCTest
import LocationContracts
@testable import AppModel

@MainActor
final class RouteModelTests: XCTestCase {
    private func makeModel(
        session: FakeSession = FakeSession(),
        routing: FakeRoutingProvider,
        driving: FakeDrivingCompiler = FakeDrivingCompiler(),
        routingEnabled: Bool = true,
        routingIsSynthetic: Bool = true
    ) -> LocationLabModel {
        LocationLabModel(
            dependencies: AppDependencies(importer: FakeImporter(), replay: FakeReplayCompiler(), driving: driving, routing: routing, session: session),
            executionMode: .preview,
            mode: .drive,
            routingEnabled: routingEnabled,
            routingIsSynthetic: routingIsSynthetic
        )
    }

    private func setEndpoints(on model: LocationLabModel, destinationLatitude: String = "37.001") throws {
        try model.setRouteEndpoints(
            originLatitudeText: "37",
            originLongitudeText: "-122",
            destinationLatitudeText: destinationLatitude,
            destinationLongitudeText: "-122"
        )
    }

    func testNoRouteRequestBeforeExplicitCalculate() async throws {
        let routing = FakeRoutingProvider()
        let model = makeModel(routing: routing)
        try setEndpoints(on: model)

        let requestCount = await routing.requestCount()
        XCTAssertEqual(requestCount, 0)
        XCTAssertNil(model.state.routePlan)
        XCTAssertNil(model.state.drivingResult)
    }

    func testRouteGateDeniesWithoutAuthorization() async throws {
        let routing = FakeRoutingProvider()
        let model = makeModel(routing: routing, routingEnabled: false)
        try setEndpoints(on: model)

        await model.calculateRoute()

        let requestCount = await routing.requestCount()
        XCTAssertEqual(requestCount, 0)
        XCTAssertEqual(model.state.errorMessage, AppErrorPresentation.notAuthorized)
        XCTAssertNil(model.state.routePlan)
    }

    func testRoutesRequestOrder() async throws {
        let routing = FakeRoutingProvider()
        await routing.pushResponse(.success(fixtureRoutePlan()))
        let driving = FakeDrivingCompiler()
        driving.setCompileResult(.success(fixtureDrivingResult()))
        let model = makeModel(routing: routing, driving: driving)
        try setEndpoints(on: model)

        await model.calculateRoute()

        let requests = await routing.recordedRequests()
        XCTAssertEqual(requests.count, 1)
        XCTAssertEqual(requests.first?.origin, fixtureCoordinate(37, -122))
        XCTAssertEqual(requests.first?.destination, fixtureCoordinate(37.001, -122))
        XCTAssertEqual(requests.first?.waypoints, [])
    }

    func testRoutePreviewDoesNotStart() async throws {
        let session = FakeSession()
        let routing = FakeRoutingProvider()
        await routing.pushResponse(.success(fixtureRoutePlan()))
        let driving = FakeDrivingCompiler()
        driving.setCompileResult(.success(fixtureDrivingResult()))
        let model = makeModel(session: session, routing: routing, driving: driving)
        try setEndpoints(on: model)

        await model.calculateRoute()

        XCTAssertNotNil(model.state.routePlan)
        XCTAssertNotNil(model.state.drivingResult)
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.start, 0)
        XCTAssertEqual(model.state.activeSessionKind, .none)
    }

    func testUnauthorizedRouteCannotCompileOrStart() async throws {
        let session = FakeSession()
        let routing = FakeRoutingProvider()
        await routing.pushResponse(.success(fixtureRoutePlan(authorized: false)))
        let driving = FakeDrivingCompiler()
        driving.setCompileResult(.success(fixtureDrivingResult()))
        let model = makeModel(session: session, routing: routing, driving: driving)
        try setEndpoints(on: model)

        await model.calculateRoute()
        model.confirmDrivingStartAtOrigin()
        await model.startDriving()

        XCTAssertEqual(driving.compileCalls().count, 0)
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.start, 0)
        XCTAssertNil(model.state.routePlan)
        XCTAssertNil(model.state.drivingResult)
        XCTAssertEqual(model.state.errorMessage, AppErrorPresentation.notAuthorized)
    }

    func testProviderFailureNoStraightLineFallback() async throws {
        let routing = FakeRoutingProvider()
        await routing.pushResponse(.failure(TestFixtureError.providerFailed))
        let driving = FakeDrivingCompiler()
        driving.setCompileResult(.success(fixtureDrivingResult()))
        let model = makeModel(routing: routing, driving: driving)
        try setEndpoints(on: model)

        await model.calculateRoute()

        XCTAssertNil(model.state.routePlan)
        XCTAssertNil(model.state.drivingResult)
        XCTAssertEqual(driving.compileCalls().count, 0)
        XCTAssertNotNil(model.state.errorMessage)
    }

    func testStaleRouteResponseIgnoredAfterEndpointChange() async throws {
        let routing = FakeRoutingProvider()
        let gate = AsyncGate()
        await routing.setGate(gate)
        await routing.pushResponse(.success(fixtureRoutePlan()))
        let driving = FakeDrivingCompiler()
        driving.setCompileResult(.success(fixtureDrivingResult()))
        let model = makeModel(routing: routing, driving: driving)
        try setEndpoints(on: model)

        let calculateTask = Task { await model.calculateRoute() }
        var requestCount = 0
        for _ in 0..<100 {
            requestCount = await routing.requestCount()
            if requestCount > 0 { break }
            await Task.yield()
        }
        XCTAssertEqual(requestCount, 1)

        try setEndpoints(on: model, destinationLatitude: "37.002")
        await gate.open()
        await calculateTask.value

        XCTAssertNil(model.state.routePlan)
        XCTAssertNil(model.state.drivingResult)
        XCTAssertEqual(driving.compileCalls().count, 0)
    }

    func testParentCancellationDoesNotPublishRoute() async throws {
        let routing = FakeRoutingProvider()
        let gate = AsyncGate()
        await routing.setGate(gate)
        await routing.pushResponse(.success(fixtureRoutePlan()))
        let driving = FakeDrivingCompiler()
        driving.setCompileResult(.success(fixtureDrivingResult()))
        let model = makeModel(routing: routing, driving: driving)
        try setEndpoints(on: model)

        let calculateTask = Task { await model.calculateRoute() }
        var requestCount = 0
        for _ in 0..<100 {
            requestCount = await routing.requestCount()
            if requestCount > 0 { break }
            await Task.yield()
        }
        XCTAssertEqual(requestCount, 1)

        calculateTask.cancel()
        await gate.open()
        await calculateTask.value

        XCTAssertNil(model.state.routePlan)
        XCTAssertNil(model.state.drivingResult)
        XCTAssertFalse(model.state.isCalculatingRoute)
        XCTAssertFalse(model.state.isCompilingRoute)
        XCTAssertEqual(driving.compileCalls().count, 0)
    }

    func testDrivingStartsAtOneX() async throws {
        let session = FakeSession()
        let routing = FakeRoutingProvider()
        await routing.pushResponse(.success(fixtureRoutePlan()))
        let driving = FakeDrivingCompiler()
        driving.setCompileResult(.success(fixtureDrivingResult()))
        let model = makeModel(session: session, routing: routing, driving: driving)
        try setEndpoints(on: model)
        await model.calculateRoute()

        model.confirmDrivingStartAtOrigin()
        await model.startDriving()

        let starts = await session.recordedStarts()
        XCTAssertEqual(starts.count, 1)
        XCTAssertEqual(starts.first?.rate, 1)
        XCTAssertEqual(starts.first?.timeline.source, .generatedDriving)
        XCTAssertEqual(model.state.activeSessionKind, .driving)
    }

    func testRouteWarningsAndETASeparate() async throws {
        let routing = FakeRoutingProvider()
        let plan = fixtureRoutePlan(retrievedAt: Date(timeIntervalSince1970: 500))
        await routing.pushResponse(.success(plan))
        let driving = FakeDrivingCompiler()
        driving.setCompileResult(.success(DrivingResult(
            timeline: fixtureTimeline(source: .generatedDriving, duration: 55),
            warnings: ["Modeled acceleration limits applied"]
        )))
        let model = makeModel(routing: routing, driving: driving)
        try setEndpoints(on: model)

        await model.calculateRoute()

        XCTAssertEqual(model.state.routePlan?.estimatedDurationSeconds, 40)
        XCTAssertEqual(model.state.drivingResult?.timeline.durationSeconds, 55)
        XCTAssertEqual(model.state.drivingResult?.warnings, ["Modeled acceleration limits applied"])
        XCTAssertEqual(model.state.routePlan?.retrievedAt, Date(timeIntervalSince1970: 500))
    }

    func testGPXDoesNotUseTraffic() async {
        let routing = FakeRoutingProvider()
        let model = makeModel(routing: routing)
        model.selectMode(.gpx)

        await model.calculateRoute()

        let finalRequestCount = await routing.requestCount()
        XCTAssertEqual(finalRequestCount, 0)
        XCTAssertNil(model.state.routePlan)
        XCTAssertEqual(model.state.trafficPresentation, .unavailable)
    }
}
