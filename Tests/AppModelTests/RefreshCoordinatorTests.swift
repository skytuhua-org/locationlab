import XCTest
import LocationContracts
@testable import AppModel

@MainActor
final class RefreshCoordinatorTests: XCTestCase {
    private func makeRunningFixture() async -> (FakeSession, FakeRoutingProvider, FakeDrivingCompiler, ManualMonotonicClock, RouteRefreshCoordinator, RoutePlan, RouteRequest) {
        let session = FakeSession()
        try? await session.start(fixtureTimeline(source: .generatedDriving), playbackRate: 1)
        let routing = FakeRoutingProvider()
        let driving = FakeDrivingCompiler()
        driving.setRemainingResult(.success(fixtureLeg(duration: 10, startDistance: 3)))
        let clock = ManualMonotonicClock()
        let coordinator = RouteRefreshCoordinator(routing: routing, driving: driving, session: session, clock: clock, configuration: RouteRefreshConfiguration(intervalSeconds: 120, leadSeconds: 3))
        let route = fixtureRoutePlan()
        let request = RouteRequest(origin: route.vertices[0], destination: route.vertices[route.vertices.count - 1])
        return (session, routing, driving, clock, coordinator, route, request)
    }

    private func settle() async {
        for _ in 0..<20 { await Task.yield() }
    }

    private func start(_ coordinator: RouteRefreshCoordinator, route: RoutePlan, request: RouteRequest) {
        coordinator.start(route: route, request: request, sessionGeneration: 1)
    }

    private func assertRequestCount(_ expected: Int, routing: FakeRoutingProvider, file: StaticString = #filePath, line: UInt = #line) async {
        let count = await routing.requestCount()
        XCTAssertEqual(count, expected, file: file, line: line)
    }

    private func assertReplaceCount(_ expected: Int, session: FakeSession, file: StaticString = #filePath, line: UInt = #line) async {
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.replace, expected, file: file, line: line)
    }

    private func settleUntilReplaceCount(_ expected: Int, session: FakeSession, file: StaticString = #filePath, line: UInt = #line) async {
        for _ in 0..<1_000 {
            let counts = await session.invocationCounts()
            if counts.replace == expected { return }
            await Task.yield()
        }
        await assertReplaceCount(expected, session: session, file: file, line: line)
    }

    private func settleUntilClockDeadline(_ expected: UInt64, clock: ManualMonotonicClock, file: StaticString = #filePath, line: UInt = #line) async {
        for _ in 0..<1_000 {
            if await clock.pendingDeadline() == expected { return }
            await Task.yield()
        }
        let actual = await clock.pendingDeadline()
        XCTAssertEqual(actual, Optional(expected), file: file, line: line)
    }

    func testNoRefreshBefore120Seconds() async {
        let (_, routing, _, clock, coordinator, route, request) = await makeRunningFixture()
        start(coordinator, route: route, request: request)
        await settle()
        await clock.advance(by: 119)
        await settle()
        await assertRequestCount(0, routing: routing)
    }

    func testThirtyScheduledRefreshesInOneHour() async {
        let (session, routing, _, clock, coordinator, route, request) = await makeRunningFixture()
        for _ in 0..<30 { await routing.pushResponse(.success(route)) }
        start(coordinator, route: route, request: request)
        await settle()
        let intervalNanoseconds: UInt64 = 120_000_000_000
        await settleUntilClockDeadline(intervalNanoseconds, clock: clock)
        for iteration in 1...30 {
            await clock.advance(by: 120)
            if iteration < 30 {
                await settleUntilClockDeadline(UInt64(iteration + 1) * intervalNanoseconds, clock: clock)
            }
        }
        await settleUntilReplaceCount(30, session: session)
        await assertRequestCount(30, routing: routing)
    }

    func testPausedOrStoppedNoRefresh() async {
        let (_, routing, _, clock, coordinator, route, request) = await makeRunningFixture()
        start(coordinator, route: route, request: request)
        await settle()
        coordinator.pause()
        await clock.advance(by: 240)
        await settle()
        await assertRequestCount(0, routing: routing)
        coordinator.resume()
        await clock.advance(by: 119)
        await settle()
        await assertRequestCount(0, routing: routing)
        coordinator.stop()
        await clock.advance(by: 240)
        await settle()
        await assertRequestCount(0, routing: routing)
    }

    func testOneInFlightAndNoCatchUpBurst() async {
        let (_, routing, _, clock, coordinator, route, request) = await makeRunningFixture()
        let gate = AsyncGate()
        await routing.setGate(gate)
        await routing.pushResponse(.success(route))
        await routing.pushResponse(.success(route))
        start(coordinator, route: route, request: request)
        await settle()
        await clock.advance(by: 120)
        await settle()
        await assertRequestCount(1, routing: routing)
        await clock.advance(by: 360)
        await settle()
        await assertRequestCount(1, routing: routing)
        await gate.open()
        await settle()
        await assertRequestCount(1, routing: routing)
        await clock.advance(by: 120)
        await settle()
        await assertRequestCount(2, routing: routing)
    }

    func testMissedRefreshSlotsRemainOnAbsoluteSchedule() async {
        let (_, routing, _, clock, coordinator, route, request) = await makeRunningFixture()
        let gate = AsyncGate()
        await routing.setGate(gate)
        await routing.pushResponse(.success(route))
        await routing.pushResponse(.success(route))
        start(coordinator, route: route, request: request)
        await settle()

        await clock.advance(by: 120)
        await settle()
        await assertRequestCount(1, routing: routing)

        await clock.advance(by: 230)
        await gate.open()
        await settle()

        await clock.advance(by: 9)
        await settle()
        await assertRequestCount(1, routing: routing)
        await clock.advance(by: 1)
        await settle()
        await assertRequestCount(2, routing: routing)
        await clock.advance(by: 110)
        await settle()
        await assertRequestCount(2, routing: routing)
    }

    func testChangedGeometryRetainsOldTimeline() async {
        let (session, routing, _, clock, coordinator, route, request) = await makeRunningFixture()
        let changed = fixtureRoutePlan(version: "v2", vertices: [fixtureCoordinate(1, 1), fixtureCoordinate(2, 2)])
        await routing.pushResponse(.success(changed))
        start(coordinator, route: route, request: request)
        await settle()
        await clock.advance(by: 120)
        await settle()
        XCTAssertEqual(coordinator.status, .routeChanged)
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.replace, 0)
    }

    func testSameVersionDifferentVerticesRejected() async {
        let (session, routing, _, clock, coordinator, route, request) = await makeRunningFixture()
        let changed = fixtureRoutePlan(version: route.geometryVersion, vertices: [fixtureCoordinate(1, 1), fixtureCoordinate(2, 2)])
        await routing.pushResponse(.success(changed))
        start(coordinator, route: route, request: request)
        await settle()
        await clock.advance(by: 120)
        await settle()
        XCTAssertEqual(coordinator.status, .routeChanged)
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.replace, 0)
    }

    func testStaleResponseDiscardedAfterNewSession() async {
        let (session, routing, _, clock, coordinator, route, request) = await makeRunningFixture()
        let gate = AsyncGate()
        await routing.setGate(gate)
        await routing.pushResponse(.success(route))
        start(coordinator, route: route, request: request)
        await settle()
        await clock.advance(by: 120)
        await settle()
        let requestCount = await routing.requestCount()
        XCTAssertEqual(requestCount, 1)
        coordinator.stop()
        await gate.open()
        await settle()
        XCTAssertEqual(coordinator.status, .inactive)
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.replace, 0)
    }

    func testRefreshSpliceHandshake() async {
        let (session, routing, _, clock, coordinator, route, request) = await makeRunningFixture()
        await routing.pushResponse(.success(route))
        start(coordinator, route: route, request: request)
        await settle()
        await clock.advance(by: 120)
        await settle()
        XCTAssertEqual(coordinator.status, .refreshed(retrievedAt: route.retrievedAt))
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.anchor, 1)
        XCTAssertEqual(counts.replace, 1)
    }

    func testExpiredAnchorRetriesOnce() async {
        let (session, routing, _, clock, coordinator, route, request) = await makeRunningFixture()
        await routing.pushResponse(.success(route))
        await session.pushReplacementError(ContractError.staleProposal)
        start(coordinator, route: route, request: request)
        await settle()
        await clock.advance(by: 120)
        await settle()
        XCTAssertEqual(coordinator.status, .refreshed(retrievedAt: route.retrievedAt))
        let counts = await session.invocationCounts()
        XCTAssertEqual(counts.anchor, 2)
        XCTAssertEqual(counts.replace, 1)
    }

    func testProviderFailureShowsStale() async {
        let (_, routing, _, clock, coordinator, route, request) = await makeRunningFixture()
        await routing.pushResponse(.failure(TestFixtureError.providerFailed))
        start(coordinator, route: route, request: request)
        await settle()
        await clock.advance(by: 120)
        await settle()
        XCTAssertEqual(coordinator.status, .stale)
    }

    func testNoNetworkInStrictGPX() async {
        let (_, routing, _, clock, coordinator, _, _) = await makeRunningFixture()
        await clock.advance(by: 3600)
        await settle()
        let finalRequestCount = await routing.requestCount()
        XCTAssertEqual(finalRequestCount, 0)
        XCTAssertEqual(coordinator.status, .inactive)
    }

    func testNoRouteExportOrPersistence() async {
        let (_, routing, _, clock, coordinator, route, request) = await makeRunningFixture()
        await routing.pushResponse(.success(route))
        start(coordinator, route: route, request: request)
        await settle()
        await clock.advance(by: 120)
        await settle()
        XCTAssertFalse(coordinator.updatedRoutePlan?.policy.exportAuthorized ?? true)
        XCTAssertFalse(coordinator.updatedRoutePlan?.policy.persistentStorageAuthorized ?? true)
    }
}
