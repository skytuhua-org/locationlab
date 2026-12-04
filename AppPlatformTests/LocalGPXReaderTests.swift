import Foundation
import XCTest
@testable import LocationLab

private final class RecordingSecurityScope: SecurityScopedResourceAccessing, @unchecked Sendable {
    private let lock = NSLock()
    private var startCount = 0
    private var stopCount = 0

    func startAccessing(_ url: URL) -> Bool {
        lock.lock()
        startCount += 1
        lock.unlock()
        return true
    }

    func stopAccessing(_ url: URL) {
        lock.lock()
        stopCount += 1
        lock.unlock()
    }

    func counts() -> (start: Int, stop: Int) {
        lock.lock()
        defer { lock.unlock() }
        return (startCount, stopCount)
    }
}

final class LocalGPXReaderTests: XCTestCase {
    private var temporaryDirectory: URL!

    override func setUpWithError() throws {
        temporaryDirectory = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: temporaryDirectory, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: temporaryDirectory)
    }

    private func writeFile(name: String, size: Int) throws -> URL {
        let url = temporaryDirectory.appendingPathComponent(name)
        try Data(repeating: 65, count: size).write(to: url)
        return url
    }

    func testReadsSmallLocalFileAndBalancesSecurityScope() async throws {
        let scope = RecordingSecurityScope()
        let url = try writeFile(name: "small.gpx", size: 128)

        let data = try await LocalGPXReader(securityScope: scope).read(url: url)

        XCTAssertEqual(data.count, 128)
        XCTAssertEqual(scope.counts().start, 1)
        XCTAssertEqual(scope.counts().stop, 1)
    }

    func testRejectsNetworkURLBeforeSecurityScopeAccess() async throws {
        let scope = RecordingSecurityScope()
        let url = URL(string: "https://example.invalid/private.gpx")!

        do {
            _ = try await LocalGPXReader(securityScope: scope).read(url: url)
            XCTFail("Expected network URL rejection")
        } catch {
            XCTAssertEqual(error as? LocalGPXReaderError, .unreadable)
        }
        XCTAssertEqual(scope.counts().start, 0)
        XCTAssertEqual(scope.counts().stop, 0)
    }

    func testReadsExactlyMaximumBytesAndBalancesSecurityScope() async throws {
        let scope = RecordingSecurityScope()
        let url = try writeFile(name: "exact-cap.gpx", size: LocalGPXReader.maximumBytes)

        let data = try await LocalGPXReader(securityScope: scope).read(url: url)

        XCTAssertEqual(data.count, LocalGPXReader.maximumBytes)
        XCTAssertEqual(scope.counts().start, 1)
        XCTAssertEqual(scope.counts().stop, 1)
    }

    func testOversizedFileFailsClosedAndBalancesSecurityScope() async throws {
        let scope = RecordingSecurityScope()
        let url = try writeFile(name: "oversized.gpx", size: LocalGPXReader.maximumBytes + 1)

        do {
            _ = try await LocalGPXReader(securityScope: scope).read(url: url)
            XCTFail("Expected size limit")
        } catch {
            XCTAssertEqual(error as? LocalGPXReaderError, .tooLarge)
        }
        XCTAssertEqual(scope.counts().start, 1)
        XCTAssertEqual(scope.counts().stop, 1)
    }

    func testUnreadableFileBalancesSecurityScope() async throws {
        let scope = RecordingSecurityScope()
        let url = temporaryDirectory.appendingPathComponent("missing.gpx")

        do {
            _ = try await LocalGPXReader(securityScope: scope).read(url: url)
            XCTFail("Expected unreadable error")
        } catch {
            XCTAssertEqual(error as? LocalGPXReaderError, .unreadable)
        }
        XCTAssertEqual(scope.counts().start, 1)
        XCTAssertEqual(scope.counts().stop, 1)
    }

    func testInaccessibleFileTypeFailsAndBalancesSecurityScope() async throws {
        let scope = RecordingSecurityScope()
        let url = temporaryDirectory.appendingPathComponent("directory-instead-of-file", isDirectory: true)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)

        do {
            _ = try await LocalGPXReader(securityScope: scope).read(url: url)
            XCTFail("Expected inaccessible file error")
        } catch {
            XCTAssertEqual(error as? LocalGPXReaderError, .unreadable)
        }
        XCTAssertEqual(scope.counts().start, 1)
        XCTAssertEqual(scope.counts().stop, 1)
    }

    func testCancellationIsReportedAndBalancesSecurityScope() async throws {
        let scope = RecordingSecurityScope()
        let url = try writeFile(name: "large-enough.gpx", size: LocalGPXReader.maximumBytes)
        let reader = LocalGPXReader(securityScope: scope)
        let task = Task { try await reader.read(url: url) }
        while scope.counts().start == 0 { await Task.yield() }
        task.cancel()

        do {
            _ = try await task.value
            XCTFail("Expected cancellation")
        } catch {
            XCTAssertEqual(error as? LocalGPXReaderError, .cancelled)
        }
        XCTAssertEqual(scope.counts().start, scope.counts().stop)
    }
}
