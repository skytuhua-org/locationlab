import XCTest

@MainActor
final class LocationLabUITests: XCTestCase {
    private func launchApp(extraArguments: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-uitest-preview"] + extraArguments
        app.launch()
        return app
    }

    private func typeText(_ text: String, into field: XCUIElement) {
        field.tap()
        field.typeText(text)
    }

    private func enterHoldCoordinate(_ app: XCUIApplication, latitude: String = "37", longitude: String = "-122") {
        typeText(latitude, into: app.textFields["latitude-input"])
        typeText(longitude, into: app.textFields["longitude-input"])
    }

    func testInitialInactiveNoPermission() {
        let app = launchApp()

        XCTAssertTrue(app.staticTexts["Preview only"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["mode-hold"].exists)
        XCTAssertTrue(app.buttons["mode-drive"].exists)
        XCTAssertTrue(app.buttons["mode-gpx"].exists)
        XCTAssertFalse(app.buttons["stop-session"].exists)
        XCTAssertFalse(app.alerts.firstMatch.exists)
        XCTAssertFalse(app.staticTexts["Choose a coordinate explicitly. The pin is a draft preview, not the phone's actual location."].exists)
        XCTAssertFalse(app.staticTexts["No physical device state, permissions, network routing, or current-location access is used on launch."].exists)
        XCTAssertFalse(app.staticTexts["Diagnostics and limitations"].exists)
    }

    func testHoldInvalidInputsDisabled() {
        let app = launchApp()
        enterHoldCoordinate(app, latitude: "999", longitude: "0")

        XCTAssertFalse(app.buttons["start-hold"].isEnabled)
    }

    func testExplicitHoldStartPreview() {
        let app = launchApp(extraArguments: ["-uitest-prefill-hold"])

        let start = app.buttons["start-hold"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        XCTAssertTrue(start.isEnabled)
        start.tap()

        XCTAssertTrue(app.staticTexts["Holding"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["stop-session"].exists)
        XCTAssertTrue(app.staticTexts["Last service acknowledgement: none"].exists)
        app.buttons["mode-gpx"].tap()
        let importButton = app.buttons["import-gpx"]
        let syntheticButton = app.buttons["load-synthetic-gpx"]
        XCTAssertTrue(importButton.waitForExistence(timeout: 5))
        XCTAssertTrue(syntheticButton.waitForExistence(timeout: 5))
        XCTAssertFalse(importButton.isEnabled)
        XCTAssertFalse(syntheticButton.isEnabled)
    }

    func testPauseResumeGPXSyntheticTrack() {
        let app = launchApp()
        startSyntheticReplay(app)

        XCTAssertTrue(app.staticTexts["Running"].waitForExistence(timeout: 5))
        app.buttons["pause-session"].tap()
        XCTAssertTrue(app.staticTexts["Paused"].waitForExistence(timeout: 5))
        app.buttons["resume-session"].tap()
        XCTAssertTrue(app.staticTexts["Running"].waitForExistence(timeout: 5))
    }

    func testNilRecordedSpeedIsNotDisplayedAsMovingOrZero() {
        let app = launchApp()
        startSyntheticReplay(app)

        XCTAssertTrue(app.staticTexts["Running"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Modeled speed: unavailable"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["Modeled speed: 0.0 m/s"].exists)
    }

    func testBoundaryConfirmation() {
        let app = launchApp(extraArguments: ["-uitest-fast-gpx"])
        startSyntheticReplay(app)

        XCTAssertTrue(app.staticTexts["Segment boundary"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["confirm-boundary"].isEnabled)
        app.buttons["confirm-boundary"].tap()
        XCTAssertTrue(app.staticTexts["Running"].waitForExistence(timeout: 5))
    }

    private func startSyntheticReplay(_ app: XCUIApplication) {
        app.buttons["mode-gpx"].tap()
        XCTAssertTrue(app.buttons["load-synthetic-gpx"].waitForExistence(timeout: 5))
        app.buttons["load-synthetic-gpx"].tap()
        XCTAssertTrue(app.otherElements["gpx-review-map"].waitForExistence(timeout: 5))
        let compile = app.buttons["compile-recorded-gpx"]
        XCTAssertTrue(compile.waitForExistence(timeout: 5))
        compile.tap()
        let start = app.buttons["start-replay"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        start.tap()
    }

    func testStopUnknownFailureFakeScenario() {
        let app = launchApp(extraArguments: ["-uitest-unknown-stop"])
        enterHoldCoordinate(app)
        app.buttons["start-hold"].tap()
        XCTAssertTrue(app.staticTexts["Holding"].waitForExistence(timeout: 5))

        app.buttons["stop-session"].tap()

        XCTAssertTrue(app.staticTexts["State unknown"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["clear-outcome"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["start-hold"].isEnabled)
    }

    func testRoutePreviewRequiresConfirm() {
        let app = launchApp()
        app.buttons["mode-drive"].tap()
        typeText("37", into: app.textFields["origin-latitude-input"])
        typeText("-122", into: app.textFields["origin-longitude-input"])
        typeText("37.001", into: app.textFields["destination-latitude-input"])
        typeText("-122", into: app.textFields["destination-longitude-input"])

        app.buttons["calculate-route"].tap()
        XCTAssertTrue(app.staticTexts["Synthetic route preview"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["start-driving"].isEnabled)
        app.buttons["confirm-route-origin"].tap()
        XCTAssertTrue(app.buttons["start-driving"].isEnabled)
        app.buttons["start-driving"].tap()
        XCTAssertTrue(app.staticTexts["Running"].waitForExistence(timeout: 5))
    }

    func testTrafficStaleLabel() {
        let app = launchApp(extraArguments: ["-uitest-traffic-stale"])

        XCTAssertTrue(app.staticTexts["traffic-status"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Traffic: stale"].exists)
    }

    func testDeniedUnavailableRealMode() {
        let app = launchApp(extraArguments: ["-uitest-device-unavailable"])

        XCTAssertTrue(app.staticTexts["Device simulation unavailable"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["device-unavailable-label"].exists)
        enterHoldCoordinate(app)
        XCTAssertFalse(app.buttons["start-hold"].isEnabled)
    }

    func testPlaceSearchRequiresExplicitSubmission() {
        let app = launchApp()

        let input = app.textFields["place-search-input"]
        let submit = app.buttons["place-search-submit"]
        XCTAssertTrue(input.waitForExistence(timeout: 5))
        XCTAssertTrue(submit.exists)
        XCTAssertFalse(submit.isEnabled)
        typeText("Synthetic test place", into: input)
        XCTAssertTrue(submit.isEnabled)
        XCTAssertTrue(app.staticTexts["preview-label"].exists)
    }

    func testStopPreviewDisabledAfterAcknowledgedPreviewStop() {
        let app = launchApp(extraArguments: ["-uitest-prefill-hold"])

        app.buttons["start-hold"].tap()
        XCTAssertTrue(app.staticTexts["Holding"].waitForExistence(timeout: 5))
        app.buttons["stop-session"].tap()
        XCTAssertTrue(app.staticTexts["Stopped"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["stop-session"].exists)
        XCTAssertFalse(app.buttons["stop-session"].isEnabled)
    }

    func testModeSelectorRemainsHittableAfterScrolling() {
        let app = launchApp(extraArguments: ["-uitest-prefill-hold"])

        app.buttons["start-hold"].tap()
        XCTAssertTrue(app.staticTexts["Holding"].waitForExistence(timeout: 5))
        app.buttons["stop-session"].tap()
        XCTAssertTrue(app.staticTexts["Stopped"].waitForExistence(timeout: 5))
        app.buttons["mode-drive"].tap()
        app.swipeUp()
        XCTAssertTrue(app.buttons["mode-gpx"].isHittable)
    }


    func testGPXInvalidNumericInputDisablesActions() {
        let app = launchApp()

        app.buttons["mode-gpx"].tap()
        app.buttons["load-synthetic-gpx"].tap()
        app.buttons["compile-recorded-gpx"].tap()
        let start = app.buttons["start-replay"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))

        typeText("abc", into: app.textFields["generated-speed-input"])
        XCTAssertFalse(app.buttons["compile-generated-gpx"].isEnabled)
        typeText("abc", into: app.textFields["playback-rate-input"])
        XCTAssertFalse(start.isEnabled)
    }

    func testAccessibilityIdentifiers() {
        let app = launchApp()

        XCTAssertTrue(app.buttons["mode-hold"].exists)
        XCTAssertTrue(app.buttons["mode-drive"].exists)
        XCTAssertTrue(app.buttons["mode-gpx"].exists)
        XCTAssertTrue(app.textFields["latitude-input"].exists)
        XCTAssertTrue(app.textFields["longitude-input"].exists)
        XCTAssertTrue(app.buttons["start-hold"].exists)
        XCTAssertTrue(app.staticTexts["preview-label"].exists)
    }

    func testLargeDynamicTypeAndLandscapeKeepPrimaryControlsVisible() {
        XCUIDevice.shared.orientation = .portrait
        let app = launchApp(extraArguments: ["-uitest-large-type", "-uitest-prefill-hold"])

        XCTAssertTrue(app.buttons["start-hold"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["start-hold"].isHittable)

        XCUIDevice.shared.orientation = .landscapeLeft
        XCTAssertTrue(app.buttons["start-hold"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["start-hold"].isHittable)
        XCTAssertTrue(app.staticTexts["preview-label"].exists)

        XCUIDevice.shared.orientation = .portrait
    }
}
