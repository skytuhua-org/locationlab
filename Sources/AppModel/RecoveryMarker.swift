import Foundation
import LocationContracts

/// Stores only the presence of an unreconciled real-device session. It stores no coordinates.
public struct RecoveryMarkerStore: Sendable {
    public let fileURL: URL

    public init(fileURL: URL) {
        self.fileURL = fileURL
    }

    public func markerExists() -> Bool {
        FileManager.default.fileExists(atPath: fileURL.path)
    }

    public func mark() throws {
        let directory = fileURL.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try Data([1]).write(to: fileURL, options: .atomic)
        #if os(macOS) || os(iOS) || os(tvOS) || os(watchOS)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var mutableFileURL = fileURL
        try mutableFileURL.setResourceValues(values)
        #endif
    }

    public func clear() throws {
        if markerExists() {
            try FileManager.default.removeItem(at: fileURL)
        }
    }
}

/// Conservative real-device wrapper: persist recovery state before the first possible write.
/// RecoveryClearingSession clears it only after a service-acknowledged final stop outcome. Never wrap a preview backend.
public actor RecoveryMarkingBackend: LocationBackend {
    private let backend: any LocationBackend
    private let markerStore: RecoveryMarkerStore

    public init(backend: any LocationBackend, markerStore: RecoveryMarkerStore) {
        self.backend = backend
        self.markerStore = markerStore
    }

    public func prepare() async throws -> BackendCapabilities {
        try await backend.prepare()
    }

    public func setCoordinate(_ coordinate: Coordinate, sequence: UInt64) async throws -> EmissionReceipt {
        if !markerStore.markerExists() {
            try markerStore.mark()
        }
        return try await backend.setCoordinate(coordinate, sequence: sequence)
    }

    public func clear() async throws -> StopOutcome {
        try await backend.clear()
    }

    public func disconnect() async {
        await backend.disconnect()
    }
}

/// Clears the persistent recovery marker only when the runtime's complete stop-and-clear
/// operation reaches service acknowledgement. A failed marker deletion is conservative:
/// the next launch simply requires recovery again.
public actor RecoveryClearingSession: SessionControlling {
    private let session: any SessionControlling
    private let markerStore: RecoveryMarkerStore

    public init(session: any SessionControlling, markerStore: RecoveryMarkerStore) {
        self.session = session
        self.markerStore = markerStore
    }

    public func snapshot() async -> SessionSnapshot { await session.snapshot() }
    public func hold(_ coordinate: Coordinate) async throws { try await session.hold(coordinate) }
    public func start(_ timeline: Timeline, playbackRate: Double) async throws { try await session.start(timeline, playbackRate: playbackRate) }
    public func pause() async { await session.pause() }
    public func resume() async throws { try await session.resume() }
    public func confirmNextLeg() async throws { try await session.confirmNextLeg() }
    public func drivingSpliceAnchor(leadSeconds: Double) async throws -> DrivingSpliceAnchor {
        try await session.drivingSpliceAnchor(leadSeconds: leadSeconds)
    }
    public func replaceDrivingRemainder(anchor: DrivingSpliceAnchor, suffix: TimelineLeg) async throws {
        try await session.replaceDrivingRemainder(anchor: anchor, suffix: suffix)
    }

    public func stopAndClear() async -> StopOutcome {
        let outcome = await session.stopAndClear()
        if outcome == .serviceAcknowledged {
            try? markerStore.clear()
        }
        return outcome
    }
}
