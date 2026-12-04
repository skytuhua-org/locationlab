import Foundation

/// Static, coordinate-free failures owned by DrivingCore.
public enum DrivingError: Error, Equatable, Sendable {
    case invalidGeometry
    case unsupportedZeroDistanceRoute
    case invalidGeometryVersion
    case invalidAnnotationAlignment
    case invalidLegRanges
    case invalidNumericField
    case zeroDurationOnMovingEdge
    case unauthorizedContent
    case responseLimitExceeded
    case malformedResponse
    case noRoute
    case missingCredential
    case invalidRequest
    case transportFailure
    case providerUnauthorized
    case providerRateLimited
    case providerFailure
    case cancelled
    case infeasibleProfile
    case anchorOffPath
    case anchorPastEnd
    case missingAnchorSpeed
    case infeasibleAnchor
}

/// Static warning text. These strings intentionally contain no coordinates, URLs,
/// provider payloads or personally identifying data.
public enum DrivingWarning {
    public static let missingTimingFallback = "Some edge timing is unavailable; modeled fallback speed was used."
    public static let providerDistanceMismatch = "Provider edge distances differ from route geometry; geometry-derived timing was used."
    public static let durationDiffersFromProviderETA = "Constrained driving duration differs from the provider estimate."
}
