import Foundation

public enum RecoveryMarkerState: Equatable, Sendable {
    case absent
    case required
    case unreadable
    case writeFailed
}

/// Minimal non-sensitive unresolved-device marker. Implementations persist only a Boolean.
public protocol RecoveryMarkerPersisting: AnyObject {
    func isRecoveryRequired() throws -> Bool
    func setRecoveryRequired(_ required: Bool) throws
}
