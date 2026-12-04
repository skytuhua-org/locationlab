import Foundation
import XCTest
import DeviceRuntime
import LocationContracts
@testable import LocationLab

final class DeviceSessionCompositionTests: XCTestCase {
    private var temporaryDirectory: URL!

    override func setUpWithError() throws {
        temporaryDirectory = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: temporaryDirectory, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: temporaryDirectory)
    }

    func testAbsentMarkerConstructsIdleRunnerWithoutRecovery() async throws {
        let store = FileRecoveryMarkerStore(directory: temporaryDirectory)
        let runner = DeviceSessionComposition.makeRecoveryAwareRunner(
            clock: ContinuousMonotonicClock(), backend: PreviewBackend(), recoveryStore: store
        )

        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .idle)
    }

    func testPersistedMarkerConstructsUnknownRecoveryOnlyRunner() async throws {
        let store = FileRecoveryMarkerStore(directory: temporaryDirectory)
        try store.setRecoveryRequired(true)
        let runner = DeviceSessionComposition.makeRecoveryAwareRunner(
            clock: ContinuousMonotonicClock(), backend: PreviewBackend(), recoveryStore: store
        )

        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .unknown)
        XCTAssertNil(snapshot.planned)
    }

    func testMalformedMarkerFailsClosedIntoRecoveryOnlyRunner() async throws {
        let marker = temporaryDirectory.appendingPathComponent("device-recovery.marker")
        try Data("invalid".utf8).write(to: marker)
        let runner = DeviceSessionComposition.makeRecoveryAwareRunner(
            clock: ContinuousMonotonicClock(), backend: PreviewBackend(), recoveryStore: FileRecoveryMarkerStore(directory: temporaryDirectory)
        )

        let snapshot = await runner.snapshot()
        XCTAssertEqual(snapshot.phase, .unknown)
    }
}
