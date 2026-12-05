import XCTest

@MainActor
final class LocationLabUITests: XCTestCase {
    private func launchApp(extraArguments: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-uitest-preview"] + extraArguments
        app.launch()
        return app
    }

    private func typeText(_ text: String, into field: XCUIElement, in app: XCUIApplication) {
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(text)
    }

    func testInitialInactiveNoPermission() {
        let app = launchApp()

        XCTAssertTrue(app.staticTexts["Preview only"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["mode-hold"].exists)
        XCTAssertTrue(app.buttons["mode-drive"].exists)
        XCTAssertTrue(app.buttons["mode-gpx"].exists)
        XCTAssertFalse(app.buttons["stop-session"].exists)
        XCTAssertFalse(app.alerts.firstMatch.exists)
    }

    func testHoldRequiresMapOrSearchSelection() {
        let app = launchApp()

        XCTAssertTrue(app.buttons["start-hold"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["start-hold"].isEnabled)
        XCTAssertFalse(app.textFields["latitude-input"].exists)
        XCTAssertFalse(app.textFields["longitude-input"].exists)
    }

    func testExplicitHoldStartPreview() {
        let app = launchApp(extraArguments: ["-uitest-prefill-hold"])

        let start = app.buttons["start-hold"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        XCTAssertTrue(start.isEnabled)
        start.tap()

        XCTAssertTrue(app.staticTexts["Holding"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["stop-session"].isHittable)
        XCTAssertFalse(app.staticTexts["Last service acknowledgement: none"].exists)
        XCTAssertFalse(app.buttons["pause-session"].exists)
        XCTAssertFalse(app.buttons["confirm-boundary"].exists)
        app.buttons["mode-gpx"].tap()
        XCTAssertTrue(app.buttons["stop-session"].isHittable)
        XCTAssertFalse(app.buttons["import-gpx"].exists)
        XCTAssertFalse(app.buttons["load-synthetic-gpx"].exists)
        XCTAssertFalse(app.buttons["start-replay"].exists)
    }

    func testPauseResumeGPXSyntheticTrack() {
        let app = launchApp()
        startSyntheticReplay(app)

        XCTAssertTrue(app.staticTexts["Running"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["pause-session"].isHittable)
        XCTAssertTrue(app.buttons["stop-session"].isHittable)
        XCTAssertFalse(app.buttons["confirm-boundary"].exists)
        app.buttons["pause-session"].tap()
        XCTAssertTrue(app.staticTexts["Paused"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["resume-session"].isHittable)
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
        XCTAssertTrue(app.buttons["confirm-boundary"].isHittable)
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
        let app = launchApp(extraArguments: ["-uitest-unknown-stop", "-uitest-prefill-hold"])
        app.buttons["start-hold"].tap()
        XCTAssertTrue(app.staticTexts["Holding"].waitForExistence(timeout: 5))

        app.buttons["stop-session"].tap()

        XCTAssertTrue(app.staticTexts["State unknown"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["clear-outcome"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["start-hold"].isEnabled)
    }

    func testRoutePreviewStartsDirectly() {
        let app = launchApp(extraArguments: ["-uitest-prefill-route"])
        app.buttons["mode-drive"].tap()

        app.buttons["calculate-route"].tap()
        XCTAssertTrue(app.staticTexts["Synthetic route preview"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["confirm-route-origin"].exists)
        XCTAssertTrue(app.buttons["start-driving"].isEnabled)
        app.buttons["start-driving"].tap()
        XCTAssertTrue(app.staticTexts["Running"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["pause-session"].isHittable)
        XCTAssertTrue(app.buttons["stop-session"].isHittable)
        XCTAssertFalse(app.buttons["start-driving"].exists)
    }

    func testTrafficStaleLabel() {
        let app = launchApp(extraArguments: ["-uitest-traffic-stale"])

        XCTAssertTrue(app.staticTexts["traffic-status"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Traffic: stale; last usable estimate retained"].exists)
    }

    func testDeniedUnavailableRealMode() {
        let app = launchApp(extraArguments: ["-uitest-device-unavailable", "-uitest-prefill-hold"])

        XCTAssertTrue(app.staticTexts["Device simulation unavailable"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["device-unavailable-label"].exists)
        XCTAssertFalse(app.buttons["start-hold"].isEnabled)
    }

    func testPlaceSearchRequiresExplicitSubmission() {
        let app = launchApp()

        let input = app.textFields["place-search-input"]
        let submit = app.buttons["place-search-submit"]
        XCTAssertTrue(input.waitForExistence(timeout: 5))
        XCTAssertTrue(submit.exists)
        XCTAssertFalse(submit.isEnabled)
        typeText("Synthetic test place", into: input, in: app)
        XCTAssertTrue(submit.isEnabled)
        XCTAssertTrue(app.staticTexts["preview-label"].exists)
    }

    func testStopPreviewDisabledAfterAcknowledgedPreviewStop() {
        let app = launchApp(extraArguments: ["-uitest-prefill-hold"])

        app.buttons["start-hold"].tap()
        XCTAssertTrue(app.staticTexts["Holding"].waitForExistence(timeout: 5))
        app.buttons["stop-session"].tap()
        XCTAssertTrue(app.staticTexts["Preview stopped"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["stop-session"].exists)
        XCTAssertTrue(app.buttons["start-hold"].isEnabled)
    }

    func testModeSelectorRemainsHittableAfterScrolling() {
        let app = launchApp(extraArguments: ["-uitest-prefill-hold"])

        app.buttons["start-hold"].tap()
        XCTAssertTrue(app.staticTexts["Holding"].waitForExistence(timeout: 5))
        app.buttons["stop-session"].tap()
        XCTAssertTrue(app.staticTexts["Preview stopped"].waitForExistence(timeout: 5))
        app.buttons["mode-drive"].tap()
        app.swipeUp()
        XCTAssertTrue(app.buttons["mode-gpx"].isHittable)
    }


    func testGPXInvalidNumericInputDisablesActions() {
        let app = launchApp()

        app.buttons["mode-gpx"].tap()
        app.buttons["load-synthetic-gpx"].tap()
        XCTAssertTrue(app.staticTexts["dynamic-speed-explanation"].waitForExistence(timeout: 5))
        app.buttons["compile-recorded-gpx"].tap()
        let start = app.buttons["start-replay"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))

        typeText("abc", into: app.textFields["generated-speed-input"], in: app)
        XCTAssertFalse(app.buttons["compile-generated-gpx"].isEnabled)
        typeText("abc", into: app.textFields["playback-rate-input"], in: app)
        XCTAssertFalse(start.isEnabled)
    }

    func testAccessibilityIdentifiers() {
        let app = launchApp()

        XCTAssertTrue(app.buttons["mode-hold"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["mode-drive"].exists)
        XCTAssertTrue(app.buttons["mode-gpx"].exists)
        XCTAssertTrue(app.textFields["place-search-input"].exists)
        XCTAssertTrue(app.buttons["use-current-hold-location"].exists)
        XCTAssertFalse(app.textFields["latitude-input"].exists)
        XCTAssertFalse(app.textFields["longitude-input"].exists)
        XCTAssertTrue(app.buttons["start-hold"].exists)
        XCTAssertTrue(app.staticTexts["preview-label"].exists)
    }

    func testLargeDynamicTypeAndLandscapeKeepPrimaryControlsVisible() {
        XCUIDevice.shared.orientation = .portrait
        defer { XCUIDevice.shared.orientation = .portrait }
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
