import Foundation
import CryptoKit
import LocationContracts

enum HostRelayMethod: String, Codable, Sendable {
    case snapshot
    case hold
    case start
    case pause
    case resume
    case confirmNextLeg
    case stopAndClear
    case drivingSpliceAnchor
    case replaceDrivingRemainder
}

enum HostRelayErrorKind: String, Codable, Sendable {
    case invalidCoordinate, invalidGeometry, invalidTimeline, invalidProfile
    case invalidInput, invalidResponse, unsupported, unavailable, cancelled
    case notImplemented, notAuthorized, disconnected, timedOut, staleProposal
    case operationFailed
}

struct HostRelayRequest: Codable, Sendable {
    var id: UInt64 = 0
    var token: String = ""
    var method: HostRelayMethod
    var coordinate: CoordinateDTO?
    var timeline: TimelineDTO?
    var playbackRate: Double?
    var leadSeconds: Double?
    var anchor: DrivingSpliceAnchorDTO?
    var suffix: TimelineLegDTO?
}

struct HostRelayResponse: Codable, Sendable {
    var id: UInt64
    var ok: Bool
    var errorKind: HostRelayErrorKind?
    var snapshot: SessionSnapshotDTO?
    var stopOutcome: String?
    var anchor: DrivingSpliceAnchorDTO?
}

struct CoordinateDTO: Codable, Sendable {
    var latitude: Double
    var longitude: Double

    init(_ coordinate: Coordinate) {
        latitude = coordinate.latitude
        longitude = coordinate.longitude
    }

    func value() throws -> Coordinate {
        try Coordinate(latitude: latitude, longitude: longitude)
    }
}

struct PlaybackFrameDTO: Codable, Sendable {
    var elapsedSeconds: Double
    var coordinate: CoordinateDTO
    var distanceMeters: Double
    var modeledSpeedMPS: Double?
    var modeledCourseDegrees: Double?

    init(_ frame: PlaybackFrame) {
        elapsedSeconds = frame.elapsedSeconds
        coordinate = CoordinateDTO(frame.coordinate)
        distanceMeters = frame.distanceMeters
        modeledSpeedMPS = frame.modeledSpeedMPS
        modeledCourseDegrees = frame.modeledCourseDegrees
    }

    func value() throws -> PlaybackFrame {
        PlaybackFrame(
            elapsedSeconds: elapsedSeconds,
            coordinate: try coordinate.value(),
            distanceMeters: distanceMeters,
            modeledSpeedMPS: modeledSpeedMPS,
            modeledCourseDegrees: modeledCourseDegrees
        )
    }
}

struct TimelineLegDTO: Codable, Sendable {
    var knots: [PlaybackFrameDTO]
    var sourceGapBeforeSeconds: Double?

    init(_ leg: TimelineLeg) {
        knots = leg.knots.map(PlaybackFrameDTO.init)
        sourceGapBeforeSeconds = leg.sourceGapBeforeSeconds
    }

    func value() throws -> TimelineLeg {
        try TimelineLeg(
            knots: try knots.map { try $0.value() },
            sourceGapBeforeSeconds: sourceGapBeforeSeconds
        )
    }
}

struct TimelineDTO: Codable, Sendable {
    var source: String
    var legs: [TimelineLegDTO]

    init(_ timeline: Timeline) {
        source = timeline.source.rawValue
        legs = timeline.legs.map(TimelineLegDTO.init)
    }

    func value() throws -> Timeline {
        guard let timelineSource = TimelineSource(rawValue: source) else { throw ContractError.invalidTimeline }
        return try Timeline(source: timelineSource, legs: try legs.map { try $0.value() })
    }
}

struct SessionSnapshotDTO: Codable, Sendable {
    var phase: String
    var generation: UInt64
    var timelineRevision: UInt64
    var legIndex: Int
    var legElapsedSeconds: Double
    var planned: PlaybackFrameDTO?
    var lastAcknowledgedCoordinate: CoordinateDTO?
    var lastAcknowledgedSequence: UInt64?
    var isPreviewOnly: Bool
    var stopOutcome: String?
    var message: String?

    init(_ snapshot: SessionSnapshot) {
        phase = snapshot.phase.rawValue
        generation = snapshot.generation
        timelineRevision = snapshot.timelineRevision
        legIndex = snapshot.legIndex
        legElapsedSeconds = snapshot.legElapsedSeconds
        planned = snapshot.planned.map(PlaybackFrameDTO.init)
        lastAcknowledgedCoordinate = snapshot.lastAcknowledgedCoordinate.map(CoordinateDTO.init)
        lastAcknowledgedSequence = snapshot.lastAcknowledgedSequence
        isPreviewOnly = snapshot.isPreviewOnly
        stopOutcome = snapshot.stopOutcome?.rawValue
        message = snapshot.message
    }

    func value() throws -> SessionSnapshot {
        guard let sessionPhase = SessionPhase(rawValue: phase) else { throw ContractError.invalidResponse }
        let outcome: StopOutcome?
        if let stopOutcome {
            guard let parsed = StopOutcome(rawValue: stopOutcome) else { throw ContractError.invalidResponse }
            outcome = parsed
        } else {
            outcome = nil
        }
        return SessionSnapshot(
            phase: sessionPhase,
            generation: generation,
            timelineRevision: timelineRevision,
            legIndex: legIndex,
            legElapsedSeconds: legElapsedSeconds,
            planned: try planned?.value(),
            lastAcknowledgedCoordinate: try lastAcknowledgedCoordinate?.value(),
            lastAcknowledgedSequence: lastAcknowledgedSequence,
            isPreviewOnly: isPreviewOnly,
            stopOutcome: outcome,
            message: message
        )
    }
}

struct DrivingSpliceAnchorDTO: Codable, Sendable {
    var generation: UInt64
    var revision: UInt64
    var frame: PlaybackFrameDTO

    init(_ anchor: DrivingSpliceAnchor) {
        generation = anchor.generation
        revision = anchor.revision
        frame = PlaybackFrameDTO(anchor.frame)
    }

    func value() throws -> DrivingSpliceAnchor {
        DrivingSpliceAnchor(generation: generation, revision: revision, frame: try frame.value())
    }
}

enum HostRelayWire {
    static let maximumMessageBytes = 25 * 1024 * 1024
    static let maximumFrameBytes = maximumMessageBytes * 2

    static func encode<T: Encodable>(_ value: T) throws -> Data {
        var data = try JSONEncoder().encode(value)
        data.append(0x0a)
        return data
    }

    static func decode<T: Decodable>(_ type: T.Type, line: Data) throws -> T {
        guard line.count <= maximumMessageBytes else { throw ContractError.invalidResponse }
        return try JSONDecoder().decode(type, from: line)
    }

    /// AES-GCM authenticates every valid relay message. The operator token is the shared
    /// key-derivation secret and is never sent as cleartext protocol payload bytes.
    static func encodeAuthenticated<T: Encodable>(_ value: T, token: String) throws -> Data {
        let plaintext = try JSONEncoder().encode(value)
        guard plaintext.count <= maximumMessageBytes else { throw ContractError.invalidInput }
        let key = SymmetricKey(data: SHA256.hash(data: Data(token.utf8)))
        let sealed = try AES.GCM.seal(plaintext, using: key)
        guard let combined = sealed.combined else { throw ContractError.invalidResponse }
        var data = Data(combined.base64EncodedString().utf8)
        data.append(0x0a)
        return data
    }

    static func decodeAuthenticated<T: Decodable>(_ type: T.Type, line: Data, token: String) throws -> T {
        guard line.count <= maximumFrameBytes,
              let combined = Data(base64Encoded: line) else { throw ContractError.invalidResponse }
        let key = SymmetricKey(data: SHA256.hash(data: Data(token.utf8)))
        let box = try AES.GCM.SealedBox(combined: combined)
        let plaintext = try AES.GCM.open(box, using: key)
        guard plaintext.count <= maximumMessageBytes else { throw ContractError.invalidResponse }
        return try JSONDecoder().decode(type, from: plaintext)
    }

    static func errorKind(for error: Error) -> HostRelayErrorKind {
        guard let contract = error as? ContractError else { return .operationFailed }
        switch contract {
        case .invalidCoordinate: return .invalidCoordinate
        case .invalidGeometry: return .invalidGeometry
        case .invalidTimeline: return .invalidTimeline
        case .invalidProfile: return .invalidProfile
        case .invalidInput: return .invalidInput
        case .invalidResponse: return .invalidResponse
        case .unsupported: return .unsupported
        case .unavailable: return .unavailable
        case .cancelled: return .cancelled
        case .notImplemented: return .notImplemented
        case .notAuthorized: return .notAuthorized
        case .disconnected: return .disconnected
        case .timedOut: return .timedOut
        case .staleProposal: return .staleProposal
        }
    }

    static func error(for kind: HostRelayErrorKind) -> Error {
        switch kind {
        case .invalidCoordinate: return ContractError.invalidCoordinate
        case .invalidGeometry: return ContractError.invalidGeometry
        case .invalidTimeline: return ContractError.invalidTimeline
        case .invalidProfile: return ContractError.invalidProfile
        case .invalidInput: return ContractError.invalidInput
        case .invalidResponse: return ContractError.invalidResponse
        case .unsupported: return ContractError.unsupported
        case .unavailable: return ContractError.unavailable
        case .cancelled: return ContractError.cancelled
        case .notImplemented: return ContractError.notImplemented
        case .notAuthorized: return ContractError.notAuthorized
        case .disconnected: return ContractError.disconnected
        case .timedOut: return ContractError.timedOut
        case .staleProposal: return ContractError.staleProposal
        case .operationFailed: return ContractError.invalidResponse
        }
    }

    static func tokensEqual(_ left: String, _ right: String) -> Bool {
        let a = Array(left.utf8)
        let b = Array(right.utf8)
        guard a.count == b.count else { return false }
        return zip(a, b).reduce(UInt8(0)) { $0 | ($1.0 ^ $1.1) } == 0
    }
}
