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
    case deviceValidation(consented: Bool)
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
    case dynamicSpeed(maximumMetersPerSecond: Double)
}

public struct AppState: Equatable, Sendable {
    public internal(set) var mode: AppMode
    public internal(set) var executionMode: ExecutionMode
    public internal(set) var holdLatitudeText: String
    public internal(set) var holdLongitudeText: String
    public internal(set) var holdCoordinate: Coordinate?
    public internal(set) var session: SessionSnapshot
    public internal(set) var activeTimeline: Timeline? = nil
    public internal(set) var activeTimelineRevision: UInt64 = 0
    public internal(set) var activePlaybackRate: Double = 1.0
    public internal(set) var gpxApproachRoute: [Coordinate] = []
    public internal(set) var gpxReturnRoute: [Coordinate] = []
    public internal(set) var originalTrueCoordinate: Coordinate? = nil
    public internal(set) var isDrivingBackToOrigin: Bool = false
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
    public internal(set) var originLatitudeText: String
    public internal(set) var originLongitudeText: String
    public internal(set) var destinationLatitudeText: String
    public internal(set) var destinationLongitudeText: String
    public internal(set) var originCoordinate: Coordinate?
    public internal(set) var destinationCoordinate: Coordinate?
    public internal(set) var routeRequest: RouteRequest?
    public internal(set) var routePlan: RoutePlan?
    public internal(set) var drivingResult: DrivingResult?
    public internal(set) var activeRouteRequest: RouteRequest?
    public internal(set) var activeRoutePlan: RoutePlan?
    public internal(set) var isCalculatingRoute: Bool
    public internal(set) var isCompilingRoute: Bool
    public internal(set) var routeStartConfirmed: Bool
    public internal(set) var routingEnabled: Bool
    public internal(set) var routeDataIsSynthetic: Bool
    public internal(set) var trafficRefreshOptIn: Bool
    public internal(set) var recoveryMarker: RecoveryMarkerState
    public internal(set) var recoveryRestoreRequired: Bool
    public internal(set) var trafficAcceptedMonotonicNanoseconds: UInt64?
    public internal(set) var hostRelayConnected: Bool
    public internal(set) var hostRelayReachable: Bool
    public internal(set) var isConfiguringHostRelay: Bool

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
        canUseGeneratedTiming: Bool = false,
        originLatitudeText: String = "",
        originLongitudeText: String = "",
        destinationLatitudeText: String = "",
        destinationLongitudeText: String = "",
        originCoordinate: Coordinate? = nil,
        destinationCoordinate: Coordinate? = nil,
        routeRequest: RouteRequest? = nil,
        routePlan: RoutePlan? = nil,
        drivingResult: DrivingResult? = nil,
        activeRouteRequest: RouteRequest? = nil,
        activeRoutePlan: RoutePlan? = nil,
        isCalculatingRoute: Bool = false,
        isCompilingRoute: Bool = false,
        routeStartConfirmed: Bool = false,
        routingEnabled: Bool = true,
        routeDataIsSynthetic: Bool = true,
        trafficRefreshOptIn: Bool = false,
        recoveryMarker: RecoveryMarkerState = .absent,
        recoveryRestoreRequired: Bool = false,
        trafficAcceptedMonotonicNanoseconds: UInt64? = nil,
        hostRelayConnected: Bool = false,
        hostRelayReachable: Bool = true,
        isConfiguringHostRelay: Bool = false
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
        self.originLatitudeText = originLatitudeText
        self.originLongitudeText = originLongitudeText
        self.destinationLatitudeText = destinationLatitudeText
        self.destinationLongitudeText = destinationLongitudeText
        self.originCoordinate = originCoordinate
        self.destinationCoordinate = destinationCoordinate
        self.routeRequest = routeRequest
        self.routePlan = routePlan
        self.drivingResult = drivingResult
        self.activeRouteRequest = activeRouteRequest
        self.activeRoutePlan = activeRoutePlan
        self.isCalculatingRoute = isCalculatingRoute
        self.isCompilingRoute = isCompilingRoute
        self.routeStartConfirmed = routeStartConfirmed
        self.routingEnabled = routingEnabled
        self.routeDataIsSynthetic = routeDataIsSynthetic
        self.trafficRefreshOptIn = trafficRefreshOptIn
        self.recoveryMarker = recoveryMarker
        self.recoveryRestoreRequired = recoveryRestoreRequired
        self.trafficAcceptedMonotonicNanoseconds = trafficAcceptedMonotonicNanoseconds
        self.hostRelayConnected = hostRelayConnected
        self.hostRelayReachable = hostRelayReachable
        self.isConfiguringHostRelay = isConfiguringHostRelay
    }

    public var claimsRealDevice: Bool {
        guard !session.isPreviewOnly else { return false }
        switch executionMode {
        case .deviceEnabled:
            return true
        case .deviceValidation(let consented):
            return consented
        case .preview, .deviceUnavailable:
            return false
        }
    }

    public var hasUnresolvedUnknownStop: Bool {
        session.phase == .unknown || session.stopOutcome == .unknown
    }

    public var deviceIsUnavailable: Bool {
        if case .deviceUnavailable = executionMode { return true }
        return false
    }

    public var canStopOrRecoverSession: Bool {
        let backendMayBeActive = session.phase != .idle && session.phase != .stopped
        let operationInFlight = isStarting || isImportingGPX || isCompilingGPX || isCalculatingRoute || isCompilingRoute
        return activeSessionKind != .none || backendMayBeActive || operationInFlight || recoveryRestoreRequired || hasUnresolvedUnknownStop
    }

    public var canRequestNewSession: Bool {
        let validationDenied = if case .deviceValidation(let consented) = executionMode { !consented } else { false }
        let realExecution = switch executionMode {
        case .deviceEnabled:
            true
        case .deviceValidation(let consented):
            consented
        case .preview, .deviceUnavailable:
            false
        }
        return activeSessionKind == .none && !hasUnresolvedUnknownStop && !deviceIsUnavailable && !validationDenied &&
        !(realExecution && recoveryRestoreRequired) &&
        !isStarting && !isStopping && (session.phase == .idle || session.phase == .stopped)
    }

    public var activePlaybackTotalDuration: Double? {
        activeTimeline?.durationSeconds
    }

    public var playbackProgressIsVisible: Bool {
        guard activeTimeline != nil else { return false }
        return session.timelineRevision == activeTimelineRevision
    }

    public var activePlaybackRemainingDuration: Double? {
        guard playbackProgressIsVisible, let total = activePlaybackTotalDuration, let timeline = activeTimeline else { return nil }
        let boundedLegIndex = min(max(0, session.legIndex), timeline.legs.count - 1)
        let priorElapsed = timeline.legs.prefix(boundedLegIndex).reduce(0.0) { $0 + $1.durationSeconds }
        let currentElapsed = min(session.legElapsedSeconds, timeline.legs[boundedLegIndex].durationSeconds)
        return max(0, total - priorElapsed - currentElapsed)
    }

    public var activeWallClockRemainingSeconds: Double? {
        guard let remaining = activePlaybackRemainingDuration else { return nil }
        if activeSessionKind == .gpx {
            return remaining / max(0.25, activePlaybackRate)
        }
        return remaining
    }
}
