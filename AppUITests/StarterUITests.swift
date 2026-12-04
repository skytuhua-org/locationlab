import XCTest
final class StarterUITests: XCTestCase {
    @MainActor func testScaffoldDoesNotClaimActiveSimulation() {
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.staticTexts["Implementation scaffold"].waitForExistence(timeout: 5))
    }
}
