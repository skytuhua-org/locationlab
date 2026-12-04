import Foundation
import XCTest
@testable import LocationLab

final class FileRecoveryMarkerStoreTests: XCTestCase {
    private var temporaryDirectory: URL!

    override func setUpWithError() throws {
        temporaryDirectory = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: temporaryDirectory, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: temporaryDirectory)
    }

    private func markerURL() -> URL {
        temporaryDirectory.appendingPathComponent("device-recovery.marker")
    }

    func testMissingStoreDefaultsToNoRecovery() throws {
        let store = FileRecoveryMarkerStore(directory: temporaryDirectory)
        XCTAssertFalse(try store.isRecoveryRequired())
    }

    func testSetTruePersistsOnlyABooleanMarker() throws {
        let store = FileRecoveryMarkerStore(directory: temporaryDirectory)
        try store.setRecoveryRequired(true)

        XCTAssertTrue(try store.isRecoveryRequired())
        XCTAssertEqual(try String(contentsOf: markerURL(), encoding: .utf8), "true")
    }

    func testRestartedStoreReadsUnresolvedMarker() throws {
        try FileRecoveryMarkerStore(directory: temporaryDirectory).setRecoveryRequired(true)
        XCTAssertTrue(try FileRecoveryMarkerStore(directory: temporaryDirectory).isRecoveryRequired())
    }

    func testSuccessfulClearRemovesMarker() throws {
        let store = FileRecoveryMarkerStore(directory: temporaryDirectory)
        try store.setRecoveryRequired(true)
        try store.setRecoveryRequired(false)

        XCTAssertFalse(try store.isRecoveryRequired())
        XCTAssertFalse(FileManager.default.fileExists(atPath: markerURL().path))
    }

    func testMalformedMarkerFailsClosed() throws {
        try Data("not-a-coordinate-but-invalid".utf8).write(to: markerURL())
        XCTAssertThrowsError(try FileRecoveryMarkerStore(directory: temporaryDirectory).isRecoveryRequired()) {
            XCTAssertEqual($0 as? RecoveryMarkerStoreError, .malformedMarker)
        }
    }
}
