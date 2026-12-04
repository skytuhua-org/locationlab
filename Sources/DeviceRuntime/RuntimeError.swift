import Foundation

/// Stable runtime failures with static, redacted presentation text.
public enum RuntimeError: Error, Equatable, Sendable {
    case invalidPlaybackRate
    case drivingPlaybackRateUnsupported
    case invalidSessionState
    case recoveryRequired
    case backendUnavailable
    case acknowledgementMismatch
    case sequenceOverflow
    case operationInProgress
    case notRunning
    case invalidSplice
    case invalidPairingRecord

    public var userMessage: String {
        switch self {
        case .invalidPlaybackRate:
            return "Playback rate is outside the supported range."
        case .drivingPlaybackRateUnsupported:
            return "Driving playback requires normal speed."
        case .invalidSessionState:
            return "The session cannot perform that action in its current state."
        case .recoveryRequired:
            return "A previous device session must be reconciled before starting."
        case .backendUnavailable:
            return "The selected location backend is unavailable."
        case .acknowledgementMismatch:
            return "The backend returned an inconsistent acknowledgement."
        case .sequenceOverflow:
            return "The emission sequence reached its safety limit."
        case .operationInProgress:
            return "Wait for the current session transition to finish."
        case .notRunning:
            return "No playback session is running."
        case .invalidSplice:
            return "The replacement route segment is not continuous with the active timeline."
        case .invalidPairingRecord:
            return "The pairing record is invalid."
        }
    }
}
