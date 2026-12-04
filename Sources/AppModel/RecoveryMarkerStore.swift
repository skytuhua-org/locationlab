import Foundation

public enum RecoveryMarkerState: Equatable, Sendable {
    case absent
    case required
    case unreadable
    case writeFailed
}

/// Minimal non-sensitive unresolved-device marker interface used by the app model.
public protocol RecoveryMarkerPersisting {
    func isRecoveryRequired() throws -> Bool
    func setRecoveryRequired(_ required: Bool) throws
}

extension RecoveryMarkerStore: RecoveryMarkerPersisting {
    public func isRecoveryRequired() throws -> Bool {
        markerExists()
    }

    public func setRecoveryRequired(_ required: Bool) throws {
        if required {
            try mark()
        } else {
            try clear()
        }
    }
}
