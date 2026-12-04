import XCTest
import LocationContracts
import DeviceRuntime
final class RuntimeStarterTests: XCTestCase, @unchecked Sendable {
    func testUnavailableBackendDoesNotAcknowledge() async throws {
        do { _ = try await UnavailableBackend().prepare(); XCTFail("unexpected success") }
        catch { XCTAssertEqual(error as? ContractError, .unavailable) }
        let outcome = try await UnavailableBackend().clear()
        XCTAssertEqual(outcome, .unknown)
    }
}
