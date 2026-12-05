import Foundation
import XCTest
@testable import LocationLab

final class HostRelayProvisioningTests: XCTestCase {
    private var directory: URL!

    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: directory)
    }

    func testConsumesValidProvisionAndPersistsSettings() throws {
        let provision = HostRelayProvision(token: "test-token-1234567890", port: 64028)
        try write(provision)
        var saved: HostRelayProvision?

        let consumed = try HostRelayProvisioning.consume(in: directory) { value in
            saved = value
            return true
        }

        XCTAssertTrue(consumed)
        XCTAssertEqual(saved, provision)
    }

    func testRejectsInvalidProvisionAndRemovesFile() throws {
        try Data(#"{"token":"","port":65536}"#.utf8)
            .write(to: directory.appendingPathComponent(HostRelayProvisioning.fileName))
        var saved = false

        XCTAssertThrowsError(try HostRelayProvisioning.consume(in: directory) { _ in
            saved = true
            return true
        })

        XCTAssertFalse(saved)
        XCTAssertFalse(fileExists)
    }

    func testMissingProvisionIsNotAnError() throws {
        var saved = false

        let consumed = try HostRelayProvisioning.consume(in: directory) { _ in
            saved = true
            return true
        }

        XCTAssertFalse(consumed)
        XCTAssertFalse(saved)
    }

    func testProvisionFileIsDeletedAfterImport() throws {
        try write(HostRelayProvision(token: "test-token-1234567890", port: 64028))
        XCTAssertTrue(fileExists)

        _ = try HostRelayProvisioning.consume(in: directory) { _ in true }

        XCTAssertFalse(fileExists)
    }

    private var fileExists: Bool {
        FileManager.default.fileExists(atPath: directory.appendingPathComponent(HostRelayProvisioning.fileName).path)
    }

    private func write(_ provision: HostRelayProvision) throws {
        let data = try JSONEncoder().encode(provision)
        try data.write(to: directory.appendingPathComponent(HostRelayProvisioning.fileName))
    }
}
