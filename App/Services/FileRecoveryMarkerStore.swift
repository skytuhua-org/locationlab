import Foundation
import AppModel

enum RecoveryMarkerStoreError: Error, Equatable {
    case malformedMarker
}

/// Stores only whether a device clear is unresolved. It never stores coordinates, GPX data,
/// provider material, pairing data, or any user-identifying session content.
final class FileRecoveryMarkerStore: RecoveryMarkerPersisting {
    private let fileURL: URL
    private let fileManager: FileManager

    init(directory: URL, fileManager: FileManager = .default) {
        self.fileURL = directory.appendingPathComponent("device-recovery.marker")
        self.fileManager = fileManager
    }

    static func applicationSupportStore(fileManager: FileManager = .default) throws -> FileRecoveryMarkerStore {
        let root = try fileManager.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        return FileRecoveryMarkerStore(directory: root.appendingPathComponent("LocationLab", isDirectory: true), fileManager: fileManager)
    }

    func isRecoveryRequired() throws -> Bool {
        guard fileManager.fileExists(atPath: fileURL.path) else { return false }
        let data = try Data(contentsOf: fileURL)
        if data == Data("true".utf8) { return true }
        if data == Data("false".utf8) { return false }
        throw RecoveryMarkerStoreError.malformedMarker
    }

    func setRecoveryRequired(_ required: Bool) throws {
        if !required {
            if fileManager.fileExists(atPath: fileURL.path) {
                try fileManager.removeItem(at: fileURL)
            }
            return
        }
        try fileManager.createDirectory(at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data("true".utf8).write(to: fileURL, options: [.atomic])
    }
}
