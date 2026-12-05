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

    private func assertWithinScreenBounds(_ element: XCUIElement, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        let screen = app.windows.firstMatch.frame
        let frame = element.frame
        XCTAssertGreaterThan(frame.width, 0, "Element width should be > 0", file: file, line: line)
        XCTAssertGreaterThan(frame.height, 0, "Element height should be > 0", file: file, line: line)
        XCTAssertGreaterThanOrEqual(frame.minX, screen.minX - 1, "Element clipped on left", file: file, line: line)
        XCTAssertLessThanOrEqual(frame.maxX, screen.maxX + 1, "Element clipped on right", file: file, line: line)
        XCTAssertGreaterThanOrEqual(frame.minY, screen.minY - 1, "Element clipped on top", file: file, line: line)
        XCTAssertLessThanOrEqual(frame.maxY, screen.maxY + 1, "Element clipped on bottom", file: file, line: line)
    }

    private func attachScreenshot(_ app: XCUIApplication, named name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testInitialInactiveNoPermission() {
        let app = launchApp()

        XCTAssertTrue(app.buttons["mode-hold"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["mode-drive"].exists)
        XCTAssertTrue(app.buttons["mode-gpx"].exists)
        XCTAssertFalse(app.staticTexts["Preview only"].exists)
        XCTAssertFalse(app.staticTexts["Traffic: unavailable"].exists)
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

    func testNilRecordedSpeedIsDerivedFromTimeline() {
        let app = launchApp()
        startSyntheticReplay(app)

        XCTAssertTrue(app.staticTexts["Running"].waitForExistence(timeout: 5))
        let speed = app.staticTexts.matching(
            NSPredicate(format: "label BEGINSWITH %@", "Modeled speed: ")
        ).firstMatch
        XCTAssertTrue(speed.waitForExistence(timeout: 5))
        XCTAssertFalse(speed.label.contains("unavailable"))
        XCTAssertTrue(speed.label.hasSuffix(" km/h"))
        attachScreenshot(app, named: "playback-kmh")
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
        let start = app.buttons["start-replay"]
        XCTAssertTrue(start.waitForExistence(timeout: 10))
        XCTAssertTrue(start.isEnabled)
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
        XCTAssertTrue(app.staticTexts["route-summary-metrics"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["confirm-route-origin"].exists)
        XCTAssertTrue(app.buttons["start-driving"].isEnabled)
        app.buttons["start-driving"].tap()
        XCTAssertTrue(app.staticTexts["Running"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["pause-session"].isHittable)
        XCTAssertTrue(app.buttons["stop-session"].isHittable)
        XCTAssertFalse(app.buttons["start-driving"].exists)
    }

    func testSavedLibraryPillLoadsAfterHoldAndDriveStop() {
        let app = launchApp(extraArguments: ["-uitest-prefill-hold", "-uitest-prefill-route"])

        app.buttons["mode-gpx"].tap()
        app.buttons["load-synthetic-gpx"].tap()
        let saveButton = app.buttons["save-gpx-library"]
        if saveButton.waitForExistence(timeout: 5) {
            saveButton.tap()
        }
        XCTAssertTrue(app.scrollViews["gpx-library"].buttons["Sample GPX"].waitForExistence(timeout: 5))

        app.buttons["mode-hold"].tap()
        app.buttons["start-hold"].tap()
        XCTAssertTrue(app.staticTexts["Holding"].waitForExistence(timeout: 5))
        app.buttons["stop-session"].tap()
        XCTAssertTrue(app.staticTexts["Preview stopped"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["clear-outcome"].exists)

        app.buttons["mode-drive"].tap()
        app.buttons["calculate-route"].tap()
        let startDriving = app.buttons["start-driving"]
        XCTAssertTrue(startDriving.waitForExistence(timeout: 5))
        startDriving.tap()
        XCTAssertTrue(app.staticTexts["Running"].waitForExistence(timeout: 5))
        app.buttons["stop-session"].tap()
        XCTAssertTrue(app.staticTexts["Preview stopped"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["clear-outcome"].exists)

        app.buttons["mode-gpx"].tap()
        let library = app.scrollViews["gpx-library"]
        let sample = library.buttons["Sample GPX"]
        XCTAssertTrue(sample.waitForExistence(timeout: 5))
        sample.tap()
        XCTAssertTrue(app.otherElements["gpx-review-map"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["start-replay"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["4 pts"].exists)
    }

    func testTrafficStaleLabel() {
        let app = launchApp(extraArguments: ["-uitest-traffic-stale"])

        XCTAssertTrue(app.staticTexts["traffic-status"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Traffic estimate is stale"].exists)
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
        XCTAssertFalse(app.staticTexts["dynamic-speed-explanation"].exists)
        let start = app.buttons["start-replay"]
        XCTAssertTrue(start.waitForExistence(timeout: 10))

        typeText("abc", into: app.textFields["generated-speed-input"], in: app)
        XCTAssertFalse(app.buttons["compile-generated-gpx"].isEnabled)
    }

    func testSampleGPXDefaultsToRecordedTimingAndCanSwitchToDynamic() {
        let app = launchApp()

        app.buttons["mode-gpx"].tap()
        app.buttons["load-synthetic-gpx"].tap()

        let start = app.buttons["start-replay"]
        XCTAssertTrue(start.waitForExistence(timeout: 10))
        XCTAssertTrue(start.isEnabled)
        let maximumSpeed = app.textFields["generated-speed-input"]
        XCTAssertTrue(maximumSpeed.exists)
        XCTAssertEqual(maximumSpeed.value as? String, "58")
        XCTAssertTrue(app.staticTexts["km/h"].exists)
        let recorded = app.buttons["compile-recorded-gpx"]
        XCTAssertTrue(recorded.isSelected)
        XCTAssertFalse(app.buttons["compile-generated-gpx"].isSelected)

        start.tap()
        XCTAssertTrue(app.staticTexts["Running"].waitForExistence(timeout: 5))
        let stop = app.buttons["stop-session"]
        XCTAssertTrue(stop.waitForExistence(timeout: 5))
        stop.tap()
        XCTAssertTrue(app.staticTexts["Preview stopped"].waitForExistence(timeout: 5))
        XCTAssertTrue(recorded.isSelected)

        app.buttons["mode-hold"].tap()
        app.buttons["mode-gpx"].tap()
        XCTAssertTrue(recorded.isSelected)

        app.buttons["compile-generated-gpx"].tap()
        XCTAssertTrue(app.buttons["compile-generated-gpx"].isSelected)
        XCTAssertFalse(recorded.isSelected)
        XCTAssertTrue(start.isEnabled)
        attachScreenshot(app, named: "gpx-dynamic-kmh-selected")
    }

    func testSpeedSliderETAAndGPXLibraryAndRoutingToggles() {
        let app = launchApp(extraArguments: ["-uitest-prefill-route"])

        app.buttons["mode-drive"].tap()
        let calculate = app.buttons["calculate-route"]
        XCTAssertTrue(calculate.waitForExistence(timeout: 5))
        calculate.tap()

        let driveSlider = app.sliders["drive-speed-slider"]
        XCTAssertTrue(driveSlider.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["drive-eta"].exists)
        XCTAssertFalse(app.buttons["drive-rate-2x"].exists)
        driveSlider.adjust(toNormalizedSliderPosition: 0.6)
        XCTAssertNotEqual(app.staticTexts["drive-speed-value"].label, "1x")
        assertWithinScreenBounds(driveSlider, in: app)

        app.buttons["mode-gpx"].tap()
        app.buttons["load-synthetic-gpx"].tap()
        let saveButton = app.buttons["save-gpx-library"]
        if saveButton.waitForExistence(timeout: 3) {
            saveButton.tap()
        }
        XCTAssertTrue(app.scrollViews["gpx-library"].waitForExistence(timeout: 5))

        XCTAssertTrue(app.sliders["gpx-speed-slider"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["gpx-eta"].exists)
        XCTAssertFalse(app.buttons["gpx-rate-2x"].exists)
        XCTAssertTrue(app.buttons["gpx-drive-to-start"].exists)
        XCTAssertTrue(app.buttons["gpx-drive-back"].exists)
        assertWithinScreenBounds(app.buttons["start-replay"], in: app)
    }

    func testSheetCollapseExpandAndSettingsSheet() {
        let app = launchApp()

        let handle = app.buttons["sheet-collapse-handle"]
        XCTAssertTrue(handle.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["start-hold"].exists)

        handle.tap()
        XCTAssertFalse(app.buttons["start-hold"].exists)

        handle.tap()
        XCTAssertTrue(app.buttons["start-hold"].waitForExistence(timeout: 5))

        app.buttons["diagnostics-button"].tap()
        let done = app.buttons["settings-done"]
        XCTAssertTrue(done.waitForExistence(timeout: 5))
        done.tap()
        XCTAssertTrue(app.buttons["mode-hold"].waitForExistence(timeout: 5))
    }

    func testAccessibilityIdentifiersAndNoClipping() {
        let app = launchApp()

        XCTAssertTrue(app.buttons["mode-hold"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["mode-drive"].exists)
        XCTAssertTrue(app.buttons["mode-gpx"].exists)
        XCTAssertTrue(app.textFields["place-search-input"].exists)
        XCTAssertTrue(app.buttons["use-current-hold-location"].exists)
        XCTAssertFalse(app.textFields["latitude-input"].exists)
        XCTAssertFalse(app.textFields["longitude-input"].exists)
        XCTAssertTrue(app.buttons["start-hold"].exists)

        assertWithinScreenBounds(app.buttons["mode-hold"], in: app)
        assertWithinScreenBounds(app.buttons["mode-gpx"], in: app)
        assertWithinScreenBounds(app.buttons["diagnostics-button"], in: app)
        assertWithinScreenBounds(app.buttons["start-hold"], in: app)
        assertWithinScreenBounds(app.buttons["use-current-hold-location"], in: app)
    }

    func testLargeDynamicTypeAndPortraitLockKeepPrimaryControlsVisible() {
        XCUIDevice.shared.orientation = .portrait
        defer { XCUIDevice.shared.orientation = .portrait }
        let app = launchApp(extraArguments: [
            "-UIPreferredContentSizeCategoryName",
            "UICTContentSizeCategoryAccessibilityXXXL",
            "-uitest-prefill-hold",
            "-uitest-prefill-route"
        ])

        XCTAssertTrue(app.buttons["start-hold"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["start-hold"].isHittable)
        assertWithinScreenBounds(app.buttons["start-hold"], in: app)
        XCTAssertTrue(app.otherElements["preview-map"].exists)
        XCTAssertFalse(app.buttons["mode-hold"].label.contains("…"))
        XCTAssertFalse(app.buttons["mode-drive"].label.contains("…"))
        XCTAssertFalse(app.buttons["mode-gpx"].label.contains("…"))
        attachScreenshot(app, named: "hold-max-type")

        app.buttons["mode-drive"].tap()
        let originSlot = app.buttons.matching(
            NSPredicate(format: "label BEGINSWITH[c] %@", "A")
        ).firstMatch
        let destinationSlot = app.buttons.matching(
            NSPredicate(format: "label BEGINSWITH[c] %@", "B")
        ).firstMatch
        XCTAssertTrue(originSlot.waitForExistence(timeout: 5))
        XCTAssertTrue(destinationSlot.waitForExistence(timeout: 5))
        XCTAssertFalse(originSlot.frame.intersects(destinationSlot.frame))
        assertWithinScreenBounds(originSlot, in: app)
        assertWithinScreenBounds(destinationSlot, in: app)
        XCTAssertTrue(app.otherElements["preview-map"].exists)
        attachScreenshot(app, named: "drive-max-type")

        app.buttons["mode-gpx"].tap()
        app.buttons["load-synthetic-gpx"].tap()
        XCTAssertTrue(app.otherElements["gpx-review-map"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["import-gpx"].label.contains("Import"))
        XCTAssertTrue(app.buttons["load-synthetic-gpx"].label.contains("Sample"))
        XCTAssertFalse(app.buttons["import-gpx"].label.contains("…"))
        XCTAssertFalse(app.buttons["load-synthetic-gpx"].label.contains("…"))
        XCTAssertFalse(app.buttons["compile-recorded-gpx"].label.contains("…"))
        XCTAssertFalse(app.buttons["compile-generated-gpx"].label.contains("…"))
        attachScreenshot(app, named: "gpx-max-type")

        app.buttons["mode-hold"].tap()
        XCUIDevice.shared.orientation = .landscapeLeft
        let windowFrame = app.windows.firstMatch.frame
        XCTAssertGreaterThan(windowFrame.height, windowFrame.width, "App should stay locked to portrait orientation")
        XCTAssertTrue(app.buttons["start-hold"].isHittable)
        assertWithinScreenBounds(app.buttons["start-hold"], in: app)

        XCUIDevice.shared.orientation = .portrait
    }
}
