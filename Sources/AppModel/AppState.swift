import Foundation
import LocationContracts

public enum AppMode: String, Equatable, Sendable, CaseIterable {
    case hold
    case drive
    case gpx
}

public enum ExecutionMode: Equatable, Sendable {
    case preview
    case deviceUnavailable(reason: String)
    case deviceEnabled
}

public enum ActiveSessionKind: Equatable, Sendable {
    case none
    case hold
    case gpx
    case driving
}

public enum TrafficPresentation: Equatable, Sendable {
    case unavailable
    case synthetic
    case estimated(retrievedAt: Date)
    case stale
    case modeled
}

public enum GPXTimingMode: Equatable, Sendable {
    case recorded
    case constantSpeed(metersPerSecond: Double)
}

public struct AppState: Equatable, Sendable {
    public internal(set) var mode: AppMode
    public internal(set) var executionMode: ExecutionMode
    public internal(set) var holdLatitudeText: String
    public internal(set) var holdLongitudeText: String
    public internal(set) var holdCoordinate: Coordinate?
    public internal(set) var session: SessionSnapshot
    public internal(set) var activeSessionKind: ActiveSessionKind
    public internal(set) var isStarting: Bool
    public internal(set) var isStopping: Bool
    public internal(set) var errorMessage: String?
    public internal(set) var noticeMessage: String?
    public internal(set) var clearOutcomeMessage: String?
    public internal(set) var trafficPresentation: TrafficPresentation
    public internal(set) var gpxDocument: GPXDocument?
    public internal(set) var selectedGPXTrackIndex: Int?
    public internal(set) var compiledGPXTimeline: Timeline?
    public internal(set) var isImportingGPX: Bool
    public internal(set) var isCompilingGPX: Bool
    public internal(set) var canUseGeneratedTiming: Bool

    public init(
        mode: AppMode = .hold,
        executionMode: ExecutionMode = .preview,
        holdLatitudeText: String = "",
        holdLongitudeText: String = "",
        holdCoordinate: Coordinate? = nil,
        session: SessionSnapshot = SessionSnapshot(),
        activeSessionKind: ActiveSessionKind = .none,
        isStarting: Bool = false,
        isStopping: Bool = false,
        errorMessage: String? = nil,
        noticeMessage: String? = nil,
        clearOutcomeMessage: String? = nil,
        trafficPresentation: TrafficPresentation = .unavailable,
        gpxDocument: GPXDocument? = nil,
        selectedGPXTrackIndex: Int? = nil,
        compiledGPXTimeline: Timeline? = nil,
        isImportingGPX: Bool = false,
        isCompilingGPX: Bool = false,
        canUseGeneratedTiming: Bool = false
    ) {
        self.mode = mode
        self.executionMode = executionMode
        self.holdLatitudeText = holdLatitudeText
        self.holdLongitudeText = holdLongitudeText
        self.holdCoordinate = holdCoordinate
        self.session = session
        self.activeSessionKind = activeSessionKind
        self.isStarting = isStarting
        self.isStopping = isStopping
        self.errorMessage = errorMessage
        self.noticeMessage = noticeMessage
        self.clearOutcomeMessage = clearOutcomeMessage
        self.trafficPresentation = trafficPresentation
        self.gpxDocument = gpxDocument
        self.selectedGPXTrackIndex = selectedGPXTrackIndex
        self.compiledGPXTimeline = compiledGPXTimeline
        self.isImportingGPX = isImportingGPX
        self.isCompilingGPX = isCompilingGPX
        self.canUseGeneratedTiming = canUseGeneratedTiming
    }

    public var claimsRealDevice: Bool {
        executionMode == .deviceEnabled && !session.isPreviewOnly
    }

    public var hasUnresolvedUnknownStop: Bool {
        session.phase == .unknown || session.stopOutcome == .unknown
    }
}
