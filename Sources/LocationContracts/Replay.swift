import Foundation

public struct GPXPoint: Equatable, Sendable {
    public let coordinate: Coordinate
    public let timestamp: Date?
    public let elevationMeters: Double?
    public init(coordinate: Coordinate, timestamp: Date? = nil, elevationMeters: Double? = nil) {
        self.coordinate = coordinate; self.timestamp = timestamp; self.elevationMeters = elevationMeters
    }
}
public struct GPXSegment: Equatable, Sendable {
    public let points: [GPXPoint]
    public init(points: [GPXPoint]) { self.points = points }
}
public enum GPXTrackKind: String, Equatable, Sendable { case track, route }
public struct GPXTrack: Equatable, Sendable {
    public let name: String?
    public let kind: GPXTrackKind
    public let segments: [GPXSegment]
    public init(name: String?, kind: GPXTrackKind, segments: [GPXSegment]) {
        self.name = name; self.kind = kind; self.segments = segments
    }
}
public struct ImportDiagnostic: Equatable, Sendable {
    public enum Code: String, Equatable, Sendable {
        case missingTimestamp, nonMonotonicTimestamp, equalTimeConflict, sparseSamples, segmentGap, emptySegment, extremeJump, invalidElevation
    }
    public let code: Code
    public let trackIndex: Int
    public let segmentIndex: Int?
    public let pointIndex: Int?
    public init(code: Code, trackIndex: Int, segmentIndex: Int? = nil, pointIndex: Int? = nil) {
        self.code = code; self.trackIndex = trackIndex; self.segmentIndex = segmentIndex; self.pointIndex = pointIndex
    }
}
public struct GPXDocument: Equatable, Sendable {
    public let tracks: [GPXTrack]
    public let waypoints: [GPXPoint]
    public let diagnostics: [ImportDiagnostic]
    public let originalSHA256: String
    public init(tracks: [GPXTrack], waypoints: [GPXPoint], diagnostics: [ImportDiagnostic], originalSHA256: String) {
        self.tracks = tracks; self.waypoints = waypoints; self.diagnostics = diagnostics; self.originalSHA256 = originalSHA256
    }
}
public enum GapPolicy: Equatable, Sendable { case pauseAtBoundary, reject }
public protocol GPXImporting: Sendable { func parse(_ data: Data) throws -> GPXDocument }
public protocol RecordedTrackCompiling: Sendable {
    func compile(_ track: GPXTrack, gapPolicy: GapPolicy) throws -> Timeline
    func compileConstantSpeed(_ track: GPXTrack, metersPerSecond: Double, gapPolicy: GapPolicy) throws -> Timeline
    /// Generates deterministic geometry-dependent timing. The input is a maximum speed;
    /// curved or turning sections are slower, straight sections may reach it, and selected
    /// sharp turns include brief synthetic red-light-style dwell stops.
    func compileDynamicSpeed(_ track: GPXTrack, maximumMetersPerSecond: Double, gapPolicy: GapPolicy) throws -> Timeline
}
