import Foundation
import LocationContracts

public enum CoordinateInputError: Error, Equatable, Sendable {
    case incomplete
    case invalidDecimal
    case invalidCoordinate
}

/// Static user-safe presentation. Raw network, file, transport and provider errors are never interpolated.
public enum AppErrorPresentation {
    public static let invalidCoordinate = "Enter finite decimal latitude and longitude within valid WGS84 ranges."
    public static let missingCoordinate = "Choose a coordinate before starting."
    public static let activeSession = "Stop and restore the active session before starting another one."
    public static let unavailableDevice = "Device simulation is unavailable. Review setup or use preview mode."
    public static let unresolvedUnknown = "The prior stop state is unknown. Resolve restore/setup before starting again."
    public static let operationCancelled = "The operation was cancelled."
    public static let unavailable = "This capability is unavailable."
    public static let notAuthorized = "This action is not authorized for the selected content."
    public static let invalidInput = "The input is invalid."
    public static let invalidResponse = "The service returned invalid data."
    public static let timedOut = "The operation timed out."
    public static let disconnected = "The device connection is disconnected."
    public static let unsupported = "This operation is unsupported."
    public static let genericFailure = "The operation could not be completed."
    public static let operatorConsentRequired = "Explicit operator consent is required before unverified device validation."
    public static let recoveryStoreUnavailable = "The device recovery marker could not be written. Device simulation remains blocked."
    public static let recoveryRequired = "A previous device session is unresolved. Restore and clear it before starting again."

    public static func coordinateMessage(for error: CoordinateInputError) -> String {
        invalidCoordinate
    }

    public static func message(for error: Error) -> String {
        if let coordinateError = error as? CoordinateInputError {
            return coordinateMessage(for: coordinateError)
        }
        guard let contractError = error as? ContractError else { return genericFailure }
        switch contractError {
        case .invalidCoordinate: return invalidCoordinate
        case .invalidInput, .invalidGeometry, .invalidTimeline, .invalidProfile: return invalidInput
        case .invalidResponse: return invalidResponse
        case .unsupported, .notImplemented: return unsupported
        case .unavailable: return unavailable
        case .cancelled: return operationCancelled
        case .notAuthorized: return notAuthorized
        case .disconnected: return disconnected
        case .timedOut: return timedOut
        case .staleProposal: return "The route changed before the update could be applied."
        }
    }

    public static func stopOutcomeMessage(_ outcome: StopOutcome) -> String {
        switch outcome {
        case .serviceAcknowledged:
            return "Simulation clear acknowledged. Physical location not independently verified."
        case .previewStopped:
            return "Preview stopped."
        case .unknown:
            return "Stop state is unknown. Physical location was not independently verified."
        case .notActive:
            return "No active session."
        }
    }
}
