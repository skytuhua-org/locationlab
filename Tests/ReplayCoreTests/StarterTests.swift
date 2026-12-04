import Foundation
import XCTest
import LocationContracts
import ReplayCore
final class ReplayStarterTests: XCTestCase {
    // Replace when importer is implemented. This does not test GPX correctness.
    func testStarterFailsExplicitly() {
        XCTAssertThrowsError(try GPXImporter().parse(Data())) { XCTAssertEqual($0 as? ContractError, .notImplemented) }
    }
}
