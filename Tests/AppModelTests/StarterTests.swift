import XCTest
import LocationContracts
import AppModel
final class AppModelStarterTests: XCTestCase {
    func testIdleIsNotActive() { XCTAssertEqual(SessionSnapshot().phase, .idle) }
}
