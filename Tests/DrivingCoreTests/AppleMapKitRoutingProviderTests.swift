import XCTest
import LocationContracts
@testable import DrivingCore

final class AppleMapKitRoutingProviderTests: XCTestCase {
    func testWaypointsFailClosedBeforeNetwork() async {
        let origin = try! Coordinate(latitude: 36.9741, longitude: -122.0308)
        let waypoint = try! Coordinate(latitude: 36.97, longitude: -122.025)
        let destination = try! Coordinate(latitude: 36.9638, longitude: -122.021)
        let request = RouteRequest(origin: origin, destination: destination, waypoints: [waypoint])
        do {
            _ = try await AppleMapKitRoutingProvider().route(request)
            XCTFail("multi-stop request should be rejected before any network call")
        } catch let error as ContractError {
            XCTAssertEqual(error, .invalidInput)
        } catch {
            XCTFail("unexpected error: \(error)")
        }
    }
}
