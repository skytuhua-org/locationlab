import Foundation
import XCTest
import AppModel
import DeviceRuntime
import LocationContracts
@testable import LocationLab

private struct ExpectedMarkerWriteFailure: Error {}

final class RecoveryPersistencePlatformTests: XCTestCase {
    private var temporaryDirectory: URL!

    override func setUpWithError() throws {
        temporaryDirectory = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: temporaryDirectory, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: temporaryDirectory)
    }

    private func makeStore() -> RecoveryMarkerStore {
        RecoveryMarkerStore(fileURL: temporaryDirectory.appendingPathComponent("device-recovery.marker"))
    }

    func testMarkerLifecycleUsesIsolatedStoreAndOnlyMarkerBytes() throws {
        let store = makeStore()
        XCTAssertFalse(store.markerExists())

        try store.mark()
        XCTAssertTrue(store.markerExists())
        let data = try Data(contentsOf: temporaryDirectory.appendingPathComponent("device-recovery.marker"))
        XCTAssertEqual(data, Data([1]))
        var markerURL = temporaryDirectory.appendingPathComponent("device-recovery.marker")
        XCTAssertEqual(try markerURL.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true)

        XCTAssertTrue(makeStore().markerExists())
        try store.clear()
        XCTAssertFalse(makeStore().markerExists())
    }

    func testMarkerWriteFailureFailsClosedBeforeDeviceWrite() async throws {
        let blockingFile = temporaryDirectory.appendingPathComponent("not-a-directory")
        try Data().write(to: blockingFile)
        let store = RecoveryMarkerStore(fileURL: blockingFile.appendingPathComponent("device-recovery.marker"))
        let backend = RecoveryMarkingBackend(backend: PreviewBackend(), markerStore: store)

        do {
            _ = try await backend.setCoordinate(try Coordinate(latitude: 37, longitude: -122), sequence: 0)
            XCTFail("Expected marker write failure")
        } catch {}
    }

    func testAtomicWriteFailureThroughFakeFileBoundaryFailsClosed() async throws {
        let system = RecoveryMarkerFileOperations.system
        let operations = RecoveryMarkerFileOperations(
            fileExists: system.fileExists,
            createDirectory: system.createDirectory,
            writeMarker: { _ in throw ExpectedMarkerWriteFailure() },
            removeItem: system.removeItem,
            excludeFromBackup: system.excludeFromBackup
        )
        let store = RecoveryMarkerStore(
            fileURL: temporaryDirectory.appendingPathComponent("device-recovery.marker"),
            operations: operations
        )
        let backend = RecoveryMarkingBackend(backend: PreviewBackend(), markerStore: store)

        do {
            _ = try await backend.setCoordinate(try Coordinate(latitude: 37, longitude: -122), sequence: 0)
            XCTFail("Expected fake atomic-write failure")
        } catch {}
    }

    func testMalformedMarkerRemainsRecoveryRequired() throws {
        let store = makeStore()
        try Data([0, 1, 2, 3]).write(to: store.fileURL)

        XCTAssertTrue(store.markerExists())
    }

    func testAbsentMarkerConstructsIdleRunner() async {
        let session = PreviewComposition.makeSessionController(
            backend: PreviewBackend(), clock: ContinuousMonotonicClock(), executionMode: .deviceEnabled, markerStore: makeStore()
        )

        let snapshot = await session.snapshot()
        XCTAssertEqual(snapshot.phase, .idle)
    }

    func testPersistedMarkerConstructsUnknownRecoveryOnlyRunner() async throws {
        let store = makeStore()
        try store.mark()
        let session = PreviewComposition.makeSessionController(
            backend: PreviewBackend(), clock: ContinuousMonotonicClock(), executionMode: .deviceEnabled, markerStore: store
        )

        let snapshot = await session.snapshot()
        XCTAssertEqual(snapshot.phase, .unknown)
        XCTAssertNil(snapshot.planned)
    }

    func testUnconsentedValidationDoesNotConsumeMarkerOrEnableRecoverySession() async throws {
        let store = makeStore()
        try store.mark()
        let session = PreviewComposition.makeSessionController(
            backend: PreviewBackend(), clock: ContinuousMonotonicClock(), executionMode: .deviceValidation(consented: false), markerStore: store
        )

        let snapshot = await session.snapshot()
        XCTAssertEqual(snapshot.phase, .idle)
        XCTAssertTrue(store.markerExists())
    }
}
