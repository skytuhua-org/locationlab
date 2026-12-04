import Foundation
import LocationContracts

public struct RecoveryMarkerFileOperations: Sendable {
    public let fileExists: @Sendable (URL) -> Bool
    public let createDirectory: @Sendable (URL) throws -> Void
    public let writeMarker: @Sendable (URL) throws -> Void
    public let removeItem: @Sendable (URL) throws -> Void
    public let excludeFromBackup: @Sendable (URL) throws -> Void

    public init(
        fileExists: @escaping @Sendable (URL) -> Bool,
        createDirectory: @escaping @Sendable (URL) throws -> Void,
        writeMarker: @escaping @Sendable (URL) throws -> Void,
        removeItem: @escaping @Sendable (URL) throws -> Void,
        excludeFromBackup: @escaping @Sendable (URL) throws -> Void
    ) {
        self.fileExists = fileExists
        self.createDirectory = createDirectory
        self.writeMarker = writeMarker
        self.removeItem = removeItem
        self.excludeFromBackup = excludeFromBackup
    }

    public static let system = RecoveryMarkerFileOperations(
        fileExists: { FileManager.default.fileExists(atPath: $0.path) },
        createDirectory: { try FileManager.default.createDirectory(at: $0, withIntermediateDirectories: true) },
        writeMarker: { try Data([1]).write(to: $0, options: .atomic) },
        removeItem: { try FileManager.default.removeItem(at: $0) },
        excludeFromBackup: { url in
            #if os(macOS) || os(iOS) || os(tvOS) || os(watchOS)
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            var mutableURL = url
            try mutableURL.setResourceValues(values)
            #endif
        }
    )
}

/// Stores only the presence of an unreconciled real-device session. It stores no coordinates.
public struct RecoveryMarkerStore: Sendable {
    public let fileURL: URL
    private let operations: RecoveryMarkerFileOperations

    public init(fileURL: URL, operations: RecoveryMarkerFileOperations = .system) {
        self.fileURL = fileURL
        self.operations = operations
    }

    public func markerExists() -> Bool {
        operations.fileExists(fileURL)
    }

    public func mark() throws {
        let directory = fileURL.deletingLastPathComponent()
        try operations.createDirectory(directory)
        try operations.writeMarker(fileURL)
        try operations.excludeFromBackup(fileURL)
    }

    public func clear() throws {
        if markerExists() {
            try operations.removeItem(fileURL)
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
