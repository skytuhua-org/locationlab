import XCTest
import LocationContracts
import DrivingCore
final class DrivingStarterTests: XCTestCase, @unchecked Sendable {
    func testUnauthorizedProviderFailsClosed() async throws {
        let a = try Coordinate(latitude: 0, longitude: 0)
        do { _ = try await UnavailableRoutingProvider().route(RouteRequest(origin: a, destination: a)); XCTFail("unexpected success") }
        catch { XCTAssertEqual(error as? ContractError, .notAuthorized) }
    }
}
