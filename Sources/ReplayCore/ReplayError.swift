import Foundation

/// Stable typed failures for GPX import and replay compilation.
/// Messages are intentionally static and contain no file names, coordinates, URLs, or user content.
public enum ReplayError: Error, Equatable, Sendable {
    case emptyInput
    case resourceLimit
    case unsupportedEncoding
    case unsafeXML
    case malformedXML
    case invalidStructure
    case invalidPoint
    case invalidTimestamp
    case invalidTrack
    case missingTimestamp
    case nonMonotonicTimestamp
    case equalTimeConflict
    case extremeJump
    case invalidSpeed
    case multipleSegments
    case cancelled
}

extension ReplayError: LocalizedError {
    public var errorDescription: String? {
        switch self {
        case .emptyInput: return "The GPX input is empty."
        case .resourceLimit: return "The GPX input exceeds a supported resource limit."
        case .unsupportedEncoding: return "The GPX input is not UTF-8."
        case .unsafeXML: return "The GPX input contains unsupported XML declarations."
        case .malformedXML: return "The GPX input is not well-formed XML."
        case .invalidStructure: return "The GPX document structure is invalid."
        case .invalidPoint: return "A GPX point is invalid."
        case .invalidTimestamp: return "A GPX timestamp is invalid."
        case .invalidTrack: return "The GPX track is invalid."
        case .missingTimestamp: return "A recorded GPX point is missing a timestamp."
        case .nonMonotonicTimestamp: return "GPX timestamps move backwards."
        case .equalTimeConflict: return "Distinct GPX coordinates have the same timestamp."
        case .extremeJump: return "The GPX track implies unsupported movement."
        case .invalidSpeed: return "The selected speed is invalid."
        case .multipleSegments: return "The selected GPX track has multiple segments."
        case .cancelled: return "The operation was cancelled."
        }
    }
}
