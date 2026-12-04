import XCTest
import LocationContracts
import DeviceRuntime
@testable import AppModel

private struct ExpectedMarkerIOFailure: Error {}

private actor ProbeBackend: LocationBackend {
    var clearOutcome: StopOutcome = .serviceAcknowledged
    let markerStore: RecoveryMarkerStore?
    private(set) var setCalls = 0
    private(set) var markerPresentDuringSet = false

    init(markerStore: RecoveryMarkerStore? = nil) {
        self.markerStore = markerStore
    }

    func prepare() async throws -> BackendCapabilities {
        BackendCapabilities(canSetCoordinate: true, isPreviewOnly: false)
    }

    func setCoordinate(_ coordinate: Coordinate, sequence: UInt64) async throws -> EmissionReceipt {
        setCalls += 1
        markerPresentDuringSet = markerStore?.markerExists() ?? false
        return EmissionReceipt(sequence: sequence, serviceAcknowledged: true)
    }

    func clear() async throws -> StopOutcome { clearOutcome }
    func disconnect() async {}
}

final class RecoveryMarkerTests: XCTestCase {
    private func makeStore() throws -> (RecoveryMarkerStore, URL) {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let url = directory.appendingPathComponent("recovery.marker")
        return (RecoveryMarkerStore(fileURL: url), directory)
    }

    func testMarkerIsPresentBeforeFirstWriteAndBackendClearRetainsIt() async throws {
        let (store, directory) = try makeStore()
        defer { try? FileManager.default.removeItem(at: directory) }
        let probe = ProbeBackend(markerStore: store)
        let backend = RecoveryMarkingBackend(backend: probe, markerStore: store)
        let coordinate = try Coordinate(latitude: 37, longitude: -122)

        _ = try await backend.setCoordinate(coordinate, sequence: 0)
        XCTAssertTrue(store.markerExists())
        let markerWasPresent = await probe.markerPresentDuringSet
        XCTAssertTrue(markerWasPresent)

        let outcome = try await backend.clear()
        XCTAssertEqual(outcome, .serviceAcknowledged)
        XCTAssertTrue(store.markerExists(), "only the final session outcome may clear recovery state")
    }


    #if os(macOS) || os(iOS)
    func testMarkerIsExcludedFromBackup() throws {
        let (store, directory) = try makeStore()
        defer { try? FileManager.default.removeItem(at: directory) }

        try store.mark()

        var url = store.fileURL
        let values = try url.resourceValues(forKeys: [.isExcludedFromBackupKey])
        XCTAssertEqual(values.isExcludedFromBackup, true)
    }
    #endif

    func testMarkerWriteFailurePreventsDeviceWrite() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let blockingFile = directory.appendingPathComponent("not-a-directory")
        try Data().write(to: blockingFile)
        let store = RecoveryMarkerStore(fileURL: blockingFile.appendingPathComponent("recovery.marker"))
        let probe = ProbeBackend(markerStore: store)
        let backend = RecoveryMarkingBackend(backend: probe, markerStore: store)

        do {
            _ = try await backend.setCoordinate(try Coordinate(latitude: 37, longitude: -122), sequence: 0)
            XCTFail("marker failure must fail closed")
        } catch {}
        let setCalls = await probe.setCalls
        XCTAssertEqual(setCalls, 0)
    }

    func testAtomicWriteFailureThroughFakeFileBoundaryPreventsDeviceWrite() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let system = RecoveryMarkerFileOperations.system
        let operations = RecoveryMarkerFileOperations(
            fileExists: system.fileExists,
            createDirectory: system.createDirectory,
            writeMarker: { _ in throw ExpectedMarkerIOFailure() },
            removeItem: system.removeItem,
            excludeFromBackup: system.excludeFromBackup
        )
        let store = RecoveryMarkerStore(fileURL: directory.appendingPathComponent("recovery.marker"), operations: operations)
        let probe = ProbeBackend(markerStore: store)
        let backend = RecoveryMarkingBackend(backend: probe, markerStore: store)

        do {
            _ = try await backend.setCoordinate(try Coordinate(latitude: 37, longitude: -122), sequence: 0)
            XCTFail("atomic write failure must fail closed")
        } catch {}
        let setCalls = await probe.setCalls
        XCTAssertEqual(setCalls, 0)
    }

    func testBackupExclusionFailureThroughFakeFileBoundaryPreventsDeviceWrite() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let system = RecoveryMarkerFileOperations.system
        let operations = RecoveryMarkerFileOperations(
            fileExists: system.fileExists,
            createDirectory: system.createDirectory,
            writeMarker: system.writeMarker,
            removeItem: system.removeItem,
            excludeFromBackup: { _ in throw ExpectedMarkerIOFailure() }
        )
        let store = RecoveryMarkerStore(fileURL: directory.appendingPathComponent("recovery.marker"), operations: operations)
        let probe = ProbeBackend(markerStore: store)
        let backend = RecoveryMarkingBackend(backend: probe, markerStore: store)

        do {
            _ = try await backend.setCoordinate(try Coordinate(latitude: 37, longitude: -122), sequence: 0)
            XCTFail("backup-exclusion failure must fail closed")
        } catch {}
        let setCalls = await probe.setCalls
        XCTAssertEqual(setCalls, 0)
    }

    func testMalformedMarkerFailsClosedAsRecoveryRequired() throws {
        let (store, directory) = try makeStore()
        defer { try? FileManager.default.removeItem(at: directory) }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try Data([0, 1, 2, 3]).write(to: store.fileURL)

        XCTAssertTrue(store.markerExists(), "malformed local state must not be treated as safely cleared")
    }

    func testRestartWithMarkerIsClearOnlyAndSuccessfulRecoveryClearsIt() async throws {
        let (store, directory) = try makeStore()
        defer { try? FileManager.default.removeItem(at: directory) }
        try store.mark()
        let probe = ProbeBackend(markerStore: store)
        let runner = SessionRunner(
            clock: ManualMonotonicClock(),
            backend: RecoveryMarkingBackend(backend: probe, markerStore: store),
            recoveryRequired: store.markerExists()
        )
        let session = RecoveryClearingSession(session: runner, markerStore: store)

        let initial = await session.snapshot()
        XCTAssertEqual(initial.phase, .unknown)
        do {
            try await session.hold(try Coordinate(latitude: 37, longitude: -122))
            XCTFail("recovery state must not start a new session")
        } catch {}
        let setCallsBeforeClear = await probe.setCalls
        XCTAssertEqual(setCallsBeforeClear, 0)

        let outcome = await session.stopAndClear()
        XCTAssertEqual(outcome, .serviceAcknowledged)
        XCTAssertFalse(store.markerExists())
        let final = await session.snapshot()
        XCTAssertEqual(final.phase, .stopped)
    }

    func testUnknownClearRetainsMarker() async throws {
        let (store, directory) = try makeStore()
        defer { try? FileManager.default.removeItem(at: directory) }
        let probe = ProbeBackend()
        await probe.setUnknownClear()
        let backend = RecoveryMarkingBackend(backend: probe, markerStore: store)
        let coordinate = try Coordinate(latitude: 37, longitude: -122)

        _ = try await backend.setCoordinate(coordinate, sequence: 0)
        let outcome = try await backend.clear()
        XCTAssertEqual(outcome, .unknown)
        XCTAssertTrue(store.markerExists())
    }
}

private extension ProbeBackend {
    func setUnknownClear() {
        clearOutcome = .unknown
    }
}

private actor ProbeSession: SessionControlling {
    var outcome: StopOutcome
    init(outcome: StopOutcome) { self.outcome = outcome }
    func snapshot() async -> SessionSnapshot { SessionSnapshot() }
    func hold(_ coordinate: Coordinate) async throws {}
    func start(_ timeline: Timeline, playbackRate: Double) async throws {}
    func pause() async {}
    func resume() async throws {}
    func confirmNextLeg() async throws {}
    func drivingSpliceAnchor(leadSeconds: Double) async throws -> DrivingSpliceAnchor { throw ContractError.invalidInput }
    func replaceDrivingRemainder(anchor: DrivingSpliceAnchor, suffix: TimelineLeg) async throws {}
    func stopAndClear() async -> StopOutcome { outcome }
}

final class RecoveryClearingSessionTests: XCTestCase {
    private func makeStore() throws -> (RecoveryMarkerStore, URL) {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        return (RecoveryMarkerStore(fileURL: directory.appendingPathComponent("recovery.marker")), directory)
    }

    func testFinalSuccessfulOutcomeClearsMarker() async throws {
        let (store, directory) = try makeStore()
        defer { try? FileManager.default.removeItem(at: directory) }
        try store.mark()
        let session = RecoveryClearingSession(session: ProbeSession(outcome: .serviceAcknowledged), markerStore: store)
        let outcome = await session.stopAndClear()
        XCTAssertEqual(outcome, .serviceAcknowledged)
        XCTAssertFalse(store.markerExists())
    }

    func testNotActiveDoesNotResolvePriorProcessMarker() async throws {
        let (store, directory) = try makeStore()
        defer { try? FileManager.default.removeItem(at: directory) }
        try store.mark()
        let session = RecoveryClearingSession(session: ProbeSession(outcome: .notActive), markerStore: store)
        let outcome = await session.stopAndClear()
        XCTAssertEqual(outcome, .notActive)
        XCTAssertTrue(store.markerExists())
    }

    func testFinalUnknownOutcomeRetainsMarker() async throws {
        let (store, directory) = try makeStore()
        defer { try? FileManager.default.removeItem(at: directory) }
        try store.mark()
        let session = RecoveryClearingSession(session: ProbeSession(outcome: .unknown), markerStore: store)
        let outcome = await session.stopAndClear()
        XCTAssertEqual(outcome, .unknown)
        XCTAssertTrue(store.markerExists())
    }
}
