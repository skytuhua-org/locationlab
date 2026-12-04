import Foundation
import XCTest
import LocationContracts
@testable import AppModel

@MainActor
final class TrafficFreshnessTests: XCTestCase {
    private func makeModel(clock: ManualMonotonicClock, routing: FakeRoutingProvider) -> LocationLabModel {
        let driving = FakeDrivingCompiler()
        driving.setCompileResult(.success(fixtureDrivingResult()))
        return LocationLabModel(
            dependencies: AppDependencies(
                importer: FakeImporter(), replay: FakeReplayCompiler(), driving: driving,
                routing: routing, session: FakeSession()
            ),
            executionMode: .preview,
            mode: .drive,
            routingIsSynthetic: false,
            refreshClock: clock
        )
    }

    private func calculateRoute(model: LocationLabModel) async {
        try! model.setRouteEndpoints(
            originLatitudeText: "37", originLongitudeText: "-122",
            destinationLatitudeText: "37.001", destinationLongitudeText: "-122"
        )
        await model.calculateRoute()
    }

    func testTrafficAgesWhileUIInactiveWithoutAutomaticRequestBurst() async {
        let clock = ManualMonotonicClock()
        let routing = FakeRoutingProvider()
        let route = fixtureRoutePlan(retrievedAt: Date(timeIntervalSince1970: 100))
        await routing.pushResponse(.success(route))
        let model = makeModel(clock: clock, routing: routing)
        await calculateRoute(model: model)
        guard case .estimated = model.state.trafficPresentation else {
            XCTFail("Expected live estimate before aging")
            return
        }

        model.sceneDidBecomeInactive()
        await clock.advance(by: 361)
        await model.sceneDidBecomeActive()

        XCTAssertEqual(model.state.trafficPresentation, .stale)
        let requestCount = await routing.requestCount()
        XCTAssertEqual(requestCount, 1)
    }

    func testWallClockMetadataDoesNotRenewTrafficFreshness() async {
        let clock = ManualMonotonicClock()
        let routing = FakeRoutingProvider()
        let futureRoute = fixtureRoutePlan(retrievedAt: Date(timeIntervalSince1970: 4_000_000_000))
        await routing.pushResponse(.success(futureRoute))
        let model = makeModel(clock: clock, routing: routing)
        await calculateRoute(model: model)

        model.sceneDidBecomeInactive()
        await clock.advance(by: 361)
        await model.sceneDidBecomeActive()

        XCTAssertEqual(model.state.trafficPresentation, .stale)
    }
}
