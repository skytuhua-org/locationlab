import Foundation
import Observation
import LocationContracts
import HostRelay

@MainActor
@Observable
public final class LocationLabModel {
    public static let maximumGPXImportBytes = 25 * 1024 * 1024

    public private(set) var state: AppState

    @ObservationIgnored private let dependencies: AppDependencies
    @ObservationIgnored private var sessionEpoch: UInt64 = 0
    @ObservationIgnored private var snapshotRefreshEpoch: UInt64 = 0
    @ObservationIgnored private var draftEpoch: UInt64 = 0
    @ObservationIgnored private var nextOperationID: UInt64 = 0
    @ObservationIgnored private var activeHoldOperationID: UInt64?
    @ObservationIgnored private var activeGPXOperationID: UInt64?
    @ObservationIgnored private var importWorker: Task<GPXDocument, Error>?
    @ObservationIgnored private var compileWorker: Task<Timeline, Error>?
    @ObservationIgnored private var routeEpoch: UInt64 = 0
    @ObservationIgnored private var activeRouteOperationID: UInt64?
    @ObservationIgnored private var activeDrivingOperationID: UInt64?
    @ObservationIgnored private var routeProviderWorker: Task<RoutePlan, Error>?
    @ObservationIgnored private var routeCompileWorker: Task<DrivingResult, Error>?
    @ObservationIgnored public let refreshCoordinator: RouteRefreshCoordinator?
    @ObservationIgnored private let recoveryStore: (any RecoveryMarkerPersisting)?
    @ObservationIgnored private let freshnessClock: (any MonotonicClock)?
    @ObservationIgnored private var connectedHostRelayHost: String?
    @ObservationIgnored private var connectedHostRelayPort: UInt16?

    public init(
        dependencies: AppDependencies,
        executionMode: ExecutionMode = .preview,
        mode: AppMode = .hold,
        routingEnabled: Bool = true,
        routingIsSynthetic: Bool = true,
        initialTrafficPresentation: TrafficPresentation = .unavailable,
        trafficRefreshOptIn: Bool = false,
        refreshClock: (any MonotonicClock)? = nil,
        recoveryStore: (any RecoveryMarkerPersisting)? = nil
    ) {
        self.dependencies = dependencies
        self.recoveryStore = recoveryStore
        self.freshnessClock = refreshClock
        var initialRecoveryMarker: RecoveryMarkerState = .absent
        var initialRecoveryRestoreRequired = false
        if let recoveryStore {
            do {
                if try recoveryStore.isRecoveryRequired() {
                    initialRecoveryMarker = .required
                    initialRecoveryRestoreRequired = true
                }
            } catch {
                initialRecoveryMarker = .unreadable
                initialRecoveryRestoreRequired = true
            }
        }
        if let refreshClock {
            self.refreshCoordinator = RouteRefreshCoordinator(routing: dependencies.routing, driving: dependencies.driving, session: dependencies.session, clock: refreshClock)
        } else {
            self.refreshCoordinator = nil
        }
        self.state = AppState(
            mode: mode,
            executionMode: executionMode,
            trafficPresentation: initialTrafficPresentation,
            routingEnabled: routingEnabled,
            routeDataIsSynthetic: routingIsSynthetic,
            trafficRefreshOptIn: trafficRefreshOptIn,
            recoveryMarker: initialRecoveryMarker,
            recoveryRestoreRequired: initialRecoveryRestoreRequired
        )
    }


    /// Connects the composed session controller to an operator-owned Mac host relay.
    /// Returns true only after the host answered a snapshot request with the supplied token.
    @discardableResult
    public func connectHostRelay(
        host: String,
        portText: String,
        token: String,
        reportConnectionFeedback: Bool = true
    ) async -> Bool {
        guard let switchable = dependencies.session as? SwitchableSessionController else {
            if reportConnectionFeedback {
                state.errorMessage = "This build does not include host-relay control."
            }
            return false
        }
        let trimmedHost = host.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedHost.isEmpty,
              let portNumber = UInt16(portText.trimmingCharacters(in: .whitespacesAndNewlines)),
              portNumber != 0,
              token.count >= 16,
              !token.contains("\n"), !token.contains("\r") else {
            if reportConnectionFeedback {
                state.errorMessage = "Enter the host address, port, and token shown by locationlab-host serve."
            }
            return false
        }
        let reconnectingSameEndpoint = connectedHostRelayHost == trimmedHost && connectedHostRelayPort == portNumber
        guard reconnectingSameEndpoint || (state.activeSessionKind == .none && !state.isStarting && !state.isStopping),
              !state.isConfiguringHostRelay else {
            if reportConnectionFeedback {
                state.errorMessage = "Stop the active session before changing the host relay."
            }
            return false
        }

        state.isConfiguringHostRelay = true
        if reportConnectionFeedback {
            state.errorMessage = nil
            state.noticeMessage = nil
        }
        do {
            let snapshot = try await switchable.connectRelay(host: trimmedHost, port: portNumber, token: token)
            state.hostRelayConnected = true
            state.hostRelayReachable = true
            connectedHostRelayHost = trimmedHost
            connectedHostRelayPort = portNumber
            state.session = snapshot
            if reportConnectionFeedback {
                state.noticeMessage = "Connected to the Mac host relay. Physical-device behavior remains host-controlled and is not independently verified by this app."
            }
        } catch {
            state.hostRelayConnected = false
            if reportConnectionFeedback {
                state.errorMessage = "Could not connect to the Mac host relay. Check the address, port, token, network, and running host process."
            }
        }
        state.isConfiguringHostRelay = false
        return state.hostRelayConnected
    }

    @discardableResult
    public func connectHostRelay(
        client: HostRelayClient,
        reportConnectionFeedback: Bool = true
    ) async -> Bool {
        guard let switchable = dependencies.session as? SwitchableSessionController else {
            if reportConnectionFeedback {
                state.errorMessage = "This build does not include host-relay control."
            }
            return false
        }
        guard (state.activeSessionKind == .none || state.hostRelayConnected),
              !state.isStarting, !state.isStopping,
              !state.isConfiguringHostRelay else {
            if reportConnectionFeedback {
                state.errorMessage = "Stop the active session before changing the host relay."
            }
            return false
        }

        state.isConfiguringHostRelay = true
        if reportConnectionFeedback {
            state.errorMessage = nil
            state.noticeMessage = nil
        }
        do {
            let snapshot = try await switchable.connectRelay(client: client)
            state.hostRelayConnected = true
            state.hostRelayReachable = true
            connectedHostRelayHost = nil
            connectedHostRelayPort = nil
            state.session = snapshot
            if reportConnectionFeedback {
                state.noticeMessage = "Connected to the Mac host relay. Physical-device behavior remains host-controlled and is not independently verified by this app."
            }
        } catch {
            state.hostRelayConnected = false
            if reportConnectionFeedback {
                state.errorMessage = "Could not connect to the Mac host relay."
            }
        }
        state.isConfiguringHostRelay = false
        return state.hostRelayConnected
    }

    /// Stops and clears the relay-controlled session before falling back to the local preview.
    @discardableResult
    public func disconnectHostRelay() async -> Bool {
        guard let switchable = dependencies.session as? SwitchableSessionController else { return false }
        guard state.hostRelayConnected else { return true }
        guard !state.isStarting, !state.isStopping else {
            state.errorMessage = "Wait for the active operation before disconnecting the host relay."
            return false
        }
        state.isConfiguringHostRelay = true
        let outcome = await dependencies.session.stopAndClear()
        let snapshot = await dependencies.session.snapshot()
        let uncertainActiveEffect = outcome == .unknown && snapshot.phase != .idle && snapshot.phase != .stopped
        guard !uncertainActiveEffect else {
            state.isConfiguringHostRelay = false
            state.errorMessage = "The host did not confirm clearing the active location; keeping the relay connected."
            return false
        }
        await switchable.usePreview()
        state.hostRelayConnected = false
        state.hostRelayReachable = true
        connectedHostRelayHost = nil
        connectedHostRelayPort = nil
        state.isConfiguringHostRelay = false
        state.errorMessage = nil
        state.noticeMessage = "Host relay disconnected. Preview mode is active."
        await refreshSnapshot()
        return true
    }

    public func selectMode(_ mode: AppMode) {
        guard state.mode != mode else { return }
        cancelDraftOperations()
        state.mode = mode
    }

    public func setHoldCoordinate(latitudeText: String, longitudeText: String) throws {
        let coordinate = try CoordinateTextParser.parse(latitudeText: latitudeText, longitudeText: longitudeText)
        state.holdLatitudeText = latitudeText
        state.holdLongitudeText = longitudeText
        state.holdCoordinate = coordinate
        state.errorMessage = nil
    }

    public func startHold() async {
        await refreshSnapshot()
        guard canStartNewSession() else { return }
        guard executionAllowsStart() else { return }
        guard let coordinate = state.holdCoordinate else {
            state.errorMessage = AppErrorPresentation.missingCoordinate
            return
        }
        guard prepareRecoveryMarkerForDeviceStart() else { return }

        sessionEpoch &+= 1
        let epoch = sessionEpoch
        nextOperationID &+= 1
        let operationID = nextOperationID
        activeHoldOperationID = operationID
        state.isStarting = true
        state.errorMessage = nil
        state.clearOutcomeMessage = nil

        do {
            try await dependencies.session.hold(coordinate)
            guard epoch == sessionEpoch, activeHoldOperationID == operationID else { return }
            let snapshot = await dependencies.session.snapshot()
            guard epoch == sessionEpoch, activeHoldOperationID == operationID else { return }
            state.session = snapshot
            state.activeSessionKind = isInactive(snapshot.phase) ? .none : .hold
            state.activeTimeline = nil
        } catch {
            guard epoch == sessionEpoch, activeHoldOperationID == operationID else { return }
            await refreshSnapshot()
            guard epoch == sessionEpoch, activeHoldOperationID == operationID else { return }
            state.errorMessage = AppErrorPresentation.message(for: error)
        }
        if epoch == sessionEpoch, activeHoldOperationID == operationID {
            state.isStarting = false
            activeHoldOperationID = nil
        }
    }

    public func importGPX(_ data: Data) async {
        guard state.canRequestNewSession else { return }
        guard data.count <= Self.maximumGPXImportBytes else {
            state.errorMessage = "GPX files larger than 25 MiB are not supported."
            return
        }

        cancelImportAndCompileWorkers()
        draftEpoch &+= 1
        let epoch = draftEpoch
        state.isImportingGPX = true
        state.isCompilingGPX = false
        state.compiledGPXTimeline = nil
        state.errorMessage = nil

        let importer = dependencies.importer
        let worker = Task.detached(priority: .userInitiated) {
            try Task.checkCancellation()
            let document = try importer.parse(data)
            try Task.checkCancellation()
            return document
        }
        importWorker = worker

        do {
            let document = try await withTaskCancellationHandler {
                try await worker.value
            } onCancel: {
                worker.cancel()
            }
            guard epoch == draftEpoch else { return }
            try Task.checkCancellation()
            state.gpxDocument = document
            state.selectedGPXTrackIndex = document.tracks.count == 1 ? 0 : nil
            state.compiledGPXTimeline = nil
            state.canUseGeneratedTiming = document.diagnostics.contains { $0.code == .missingTimestamp }
        } catch {
            guard epoch == draftEpoch else { return }
            if error is CancellationError {
                state.errorMessage = nil
            } else {
                state.errorMessage = AppErrorPresentation.message(for: error)
            }
        }
        if epoch == draftEpoch {
            state.isImportingGPX = false
            importWorker = nil
        }
    }

    public func selectTrack(index: Int) {
        guard let document = state.gpxDocument, document.tracks.indices.contains(index) else {
            state.errorMessage = "Choose an available imported track."
            return
        }
        draftEpoch &+= 1
        cancelImportAndCompileWorkers()
        state.isImportingGPX = false
        state.isCompilingGPX = false
        state.canUseGeneratedTiming = document.diagnostics.contains { $0.code == .missingTimestamp && $0.trackIndex == index }
        state.selectedGPXTrackIndex = index
        state.compiledGPXTimeline = nil
        state.errorMessage = nil
    }

    public func selectWaypoint(index: Int) {
        guard let document = state.gpxDocument, document.waypoints.indices.contains(index) else {
            state.errorMessage = "Choose an available imported waypoint."
            return
        }
        let coordinate = document.waypoints[index].coordinate
        cancelDraftOperations()
        state.holdCoordinate = coordinate
        state.holdLatitudeText = String(coordinate.latitude)
        state.holdLongitudeText = String(coordinate.longitude)
        state.mode = .hold
        state.errorMessage = nil
    }

    public func compileGPX(mode: GPXTimingMode, gapPolicy: GapPolicy) async {
        if case .dynamicSpeed(let speed) = mode, !Self.isValidGPXSpeed(speed) {
            state.errorMessage = "Enter a finite maximum generated speed greater than zero and at most 360 km/h."
            return
        }
        guard let document = state.gpxDocument,
              let trackIndex = state.selectedGPXTrackIndex,
              document.tracks.indices.contains(trackIndex) else {
            state.errorMessage = "Choose an imported track before compiling replay timing."
            return
        }

        cancelImportAndCompileWorkers()
        state.isImportingGPX = false
        state.compiledGPXTimeline = nil
        draftEpoch &+= 1
        let epoch = draftEpoch
        let track = document.tracks[trackIndex]
        let missingTimestamp = document.diagnostics.contains { $0.code == .missingTimestamp && $0.trackIndex == trackIndex }
        state.isCompilingGPX = true
        state.errorMessage = nil

        let compiler = dependencies.replay
        let worker = Task.detached(priority: .userInitiated) {
            try Task.checkCancellation()
            let timeline: Timeline
            switch mode {
            case .recorded:
                timeline = try compiler.compile(track, gapPolicy: gapPolicy)
            case .dynamicSpeed(let speed):
                timeline = try compiler.compileDynamicSpeed(track, maximumMetersPerSecond: speed, gapPolicy: gapPolicy)
            }
            try Task.checkCancellation()
            return timeline
        }
        compileWorker = worker

        do {
            let timeline = try await withTaskCancellationHandler {
                try await worker.value
            } onCancel: {
                worker.cancel()
            }
            guard epoch == draftEpoch else { return }
            try Task.checkCancellation()
            state.compiledGPXTimeline = timeline
            state.canUseGeneratedTiming = missingTimestamp
        } catch {
            guard epoch == draftEpoch else { return }
            state.compiledGPXTimeline = nil
            if missingTimestamp, case .recorded = mode {
                state.canUseGeneratedTiming = true
                state.errorMessage = "Recorded timing is unavailable. Choose geometry-dependent generated timing instead."
            } else if error is CancellationError {
                state.errorMessage = nil
            } else {
                state.errorMessage = AppErrorPresentation.message(for: error)
            }
        }
        if epoch == draftEpoch {
            state.isCompilingGPX = false
            compileWorker = nil
        }
    }

    public enum GPXReturnTarget: Equatable, Sendable {
        case none
        case gpxStart
        case coordinate(Coordinate)
    }

    public func startGPX(
        playbackRate: Double,
        driveToStartFrom: Coordinate? = nil,
        returnTarget: GPXReturnTarget = .none
    ) async {
        guard playbackRate.isFinite, (0.25...4).contains(playbackRate) else {
            state.errorMessage = "Playback rate must be finite and between 0.25x and 4x."
            return
        }
        await refreshSnapshot()
        guard canStartNewSession() else { return }
        guard executionAllowsStart() else { return }
        guard let baseTimeline = state.compiledGPXTimeline else {
            state.errorMessage = "Compile the selected GPX timing before starting replay."
            return
        }
        guard baseTimeline.source == .recordedGPX || baseTimeline.source == .generatedGPX else {
            state.errorMessage = AppErrorPresentation.invalidInput
            return
        }
        guard prepareRecoveryMarkerForDeviceStart() else { return }

        sessionEpoch &+= 1
        let epoch = sessionEpoch
        nextOperationID &+= 1
        let operationID = nextOperationID
        activeGPXOperationID = operationID
        state.isStarting = true
        state.errorMessage = nil
        state.clearOutcomeMessage = nil
        state.gpxApproachRoute = []
        state.gpxReturnRoute = []

        do {
            let timeline = try await buildStitchedGPXTimeline(
                baseTimeline: baseTimeline,
                driveToStartFrom: driveToStartFrom,
                returnTarget: returnTarget
            )
            guard epoch == sessionEpoch, activeGPXOperationID == operationID else { return }
            try await dependencies.session.start(timeline, playbackRate: playbackRate)
            guard epoch == sessionEpoch, activeGPXOperationID == operationID else { return }
            let snapshot = await dependencies.session.snapshot()
            guard epoch == sessionEpoch, activeGPXOperationID == operationID else { return }
            state.session = snapshot
            state.activeSessionKind = isInactive(snapshot.phase) ? .none : .gpx
            state.activeTimeline = isInactive(snapshot.phase) ? nil : timeline
            state.activeTimelineRevision = snapshot.timelineRevision
            state.activePlaybackRate = playbackRate
        } catch {
            guard epoch == sessionEpoch, activeGPXOperationID == operationID else { return }
            await refreshSnapshot()
            guard epoch == sessionEpoch, activeGPXOperationID == operationID else { return }
            state.errorMessage = AppErrorPresentation.message(for: error)
        }
        if epoch == sessionEpoch, activeGPXOperationID == operationID {
            state.isStarting = false
            activeGPXOperationID = nil
        }
    }

    private func buildStitchedGPXTimeline(
        baseTimeline: Timeline,
        driveToStartFrom: Coordinate?,
        returnTarget: GPXReturnTarget
    ) async throws -> Timeline {
        guard driveToStartFrom != nil || returnTarget != .none,
              let gpxStart = baseTimeline.legs.first?.knots.first?.coordinate,
              let gpxEnd = baseTimeline.legs.last?.knots.last?.coordinate else {
            return baseTimeline
        }

        var approachLeg: TimelineLeg?
        if let origin = driveToStartFrom, origin.distance(to: gpxStart) > 25 {
            let request = RouteRequest(origin: origin, destination: gpxStart)
            let plan = try await dependencies.routing.route(request)
            guard plan.policy.simulationAuthorized else { throw ContractError.notAuthorized }
            let profile = try VehicleProfile()
            let result = try dependencies.driving.compile(route: plan, profile: profile)
            approachLeg = result.timeline.legs.first
            state.gpxApproachRoute = plan.vertices
        }

        var returnLeg: TimelineLeg?
        let destination: Coordinate? = switch returnTarget {
        case .none: nil
        case .gpxStart: gpxStart
        case .coordinate(let coord): coord
        }
        if let destination, gpxEnd.distance(to: destination) > 25 {
            let request = RouteRequest(origin: gpxEnd, destination: destination)
            let plan = try await dependencies.routing.route(request)
            guard plan.policy.simulationAuthorized else { throw ContractError.notAuthorized }
            let profile = try VehicleProfile()
            let result = try dependencies.driving.compile(route: plan, profile: profile)
            returnLeg = result.timeline.legs.first
            state.gpxReturnRoute = plan.vertices
        }

        guard approachLeg != nil || returnLeg != nil else { return baseTimeline }

        var mergedLegs = baseTimeline.legs
        if let approachLeg, let firstBase = mergedLegs.first {
            mergedLegs[0] = try Self.concatenateLegs(approachLeg, firstBase, sourceGapBeforeSeconds: nil)
        }
        if let returnLeg, let lastBase = mergedLegs.last {
            mergedLegs[mergedLegs.count - 1] = try Self.concatenateLegs(
                lastBase,
                returnLeg,
                sourceGapBeforeSeconds: lastBase.sourceGapBeforeSeconds
            )
        }

        var normalized: [TimelineLeg] = []
        normalized.reserveCapacity(mergedLegs.count)
        var distanceOffset = 0.0
        for (index, leg) in mergedLegs.enumerated() {
            let firstDistance = leg.knots.first?.distanceMeters ?? 0
            let shiftedKnots = leg.knots.map { knot in
                PlaybackFrame(
                    elapsedSeconds: knot.elapsedSeconds,
                    coordinate: knot.coordinate,
                    distanceMeters: distanceOffset + max(0, knot.distanceMeters - firstDistance),
                    modeledSpeedMPS: knot.modeledSpeedMPS,
                    modeledCourseDegrees: knot.modeledCourseDegrees
                )
            }
            let gap = index == 0 ? nil : leg.sourceGapBeforeSeconds
            let newLeg = try TimelineLeg(knots: shiftedKnots, sourceGapBeforeSeconds: gap)
            normalized.append(newLeg)
            distanceOffset = shiftedKnots.last?.distanceMeters ?? distanceOffset
        }
        return try Timeline(source: baseTimeline.source, legs: normalized)
    }

    private static func concatenateLegs(
        _ first: TimelineLeg,
        _ second: TimelineLeg,
        sourceGapBeforeSeconds: Double?
    ) throws -> TimelineLeg {
        guard let firstEnd = first.knots.last, let secondStart = second.knots.first else {
            return first
        }
        var knots = first.knots
        let needsTransitionStep = firstEnd.coordinate.distance(to: secondStart.coordinate) > 1.0 || second.knots.count == 1
        let timeOffset = firstEnd.elapsedSeconds + (needsTransitionStep ? 0.1 : 0.0)
        let baseDist = firstEnd.distanceMeters
        let secondBaseDist = secondStart.distanceMeters
        let secondSlice = needsTransitionStep ? second.knots[...] : second.knots.dropFirst()
        knots.reserveCapacity(knots.count + secondSlice.count)
        for knot in secondSlice {
            knots.append(
                PlaybackFrame(
                    elapsedSeconds: timeOffset + knot.elapsedSeconds,
                    coordinate: knot.coordinate,
                    distanceMeters: baseDist + max(0, knot.distanceMeters - secondBaseDist),
                    modeledSpeedMPS: knot.modeledSpeedMPS,
                    modeledCourseDegrees: knot.modeledCourseDegrees
                )
            )
        }
        return try TimelineLeg(knots: knots, sourceGapBeforeSeconds: sourceGapBeforeSeconds)
    }

    public func setRouteEndpoints(
        originLatitudeText: String,
        originLongitudeText: String,
        destinationLatitudeText: String,
        destinationLongitudeText: String
    ) throws {
        let origin = try CoordinateTextParser.parse(latitudeText: originLatitudeText, longitudeText: originLongitudeText)
        let destination = try CoordinateTextParser.parse(latitudeText: destinationLatitudeText, longitudeText: destinationLongitudeText)
        let changed = origin != state.originCoordinate || destination != state.destinationCoordinate
        if changed {
            cancelRouteOperations()
            state.routePlan = nil
            state.drivingResult = nil
            state.routeRequest = nil
            state.routeStartConfirmed = false
            state.trafficPresentation = .unavailable
            state.trafficAcceptedMonotonicNanoseconds = nil
            state.noticeMessage = nil
        }
        state.originLatitudeText = originLatitudeText
        state.originLongitudeText = originLongitudeText
        state.destinationLatitudeText = destinationLatitudeText
        state.destinationLongitudeText = destinationLongitudeText
        state.originCoordinate = origin
        state.destinationCoordinate = destination
        state.errorMessage = nil
    }

    public func calculateRoute() async {
        guard state.mode == .drive else { return }
        guard state.routingEnabled else {
            state.errorMessage = AppErrorPresentation.notAuthorized
            return
        }
        guard let origin = state.originCoordinate, let destination = state.destinationCoordinate else {
            state.errorMessage = "Choose origin and destination coordinates before calculating a route."
            return
        }

        cancelRouteOperations()
        let epoch = routeEpoch
        nextOperationID &+= 1
        let operationID = nextOperationID
        activeRouteOperationID = operationID

        let request = RouteRequest(origin: origin, destination: destination)
        state.routeRequest = request
        state.routePlan = nil
        state.drivingResult = nil
        state.routeStartConfirmed = false
        state.trafficPresentation = .unavailable
        state.trafficAcceptedMonotonicNanoseconds = nil
        state.isCalculatingRoute = true
        state.errorMessage = nil

        let provider = dependencies.routing
        let providerWorker = Task.detached(priority: .userInitiated) {
            try await provider.route(request)
        }
        routeProviderWorker = providerWorker

        do {
            let plan = try await withTaskCancellationHandler {
                try await providerWorker.value
            } onCancel: {
                providerWorker.cancel()
            }
            guard epoch == routeEpoch, activeRouteOperationID == operationID else { return }
            try Task.checkCancellation()
            guard plan.policy.simulationAuthorized else { throw ContractError.notAuthorized }
            guard plan.vertices.count >= 2, !plan.geometryVersion.isEmpty else { throw ContractError.invalidResponse }

            state.isCompilingRoute = true
            let compiler = dependencies.driving
            let profile = try VehicleProfile()
            let compileWorker = Task.detached(priority: .userInitiated) {
                try Task.checkCancellation()
                let result = try compiler.compile(route: plan, profile: profile)
                try Task.checkCancellation()
                return result
            }
            routeCompileWorker = compileWorker
            let result = try await withTaskCancellationHandler {
                try await compileWorker.value
            } onCancel: {
                compileWorker.cancel()
            }
            guard epoch == routeEpoch, activeRouteOperationID == operationID else { return }
            try Task.checkCancellation()
            guard result.timeline.source == .generatedDriving else { throw ContractError.invalidResponse }

            state.routePlan = plan
            state.drivingResult = result
            state.routeStartConfirmed = true
            state.trafficPresentation = trafficPresentation(for: plan)
            if case .estimated = state.trafficPresentation, let freshnessClock {
                state.trafficAcceptedMonotonicNanoseconds = await freshnessClock.nowNanoseconds()
            } else {
                state.trafficAcceptedMonotonicNanoseconds = nil
            }
        } catch {
            guard epoch == routeEpoch, activeRouteOperationID == operationID else { return }
            state.routePlan = nil
            state.drivingResult = nil
            state.trafficPresentation = .unavailable
            state.trafficAcceptedMonotonicNanoseconds = nil
            if error is CancellationError {
                state.errorMessage = nil
            } else {
                state.errorMessage = AppErrorPresentation.message(for: error)
            }
        }
        if epoch == routeEpoch, activeRouteOperationID == operationID {
            state.isCalculatingRoute = false
            state.isCompilingRoute = false
            routeProviderWorker = nil
            routeCompileWorker = nil
            activeRouteOperationID = nil
        }
    }

    public func confirmDrivingStartAtOrigin() {
        guard state.routePlan != nil, state.drivingResult != nil else { return }
        state.routeStartConfirmed = true
        state.errorMessage = nil
    }

    public func startDriving(speedMultiplier: Double = 1.0) async {
        guard speedMultiplier.isFinite, (0.25...4.0).contains(speedMultiplier) else {
            state.errorMessage = "Speed multiplier must be between 0.25x and 4x."
            return
        }
        guard let plan = state.routePlan, let result = state.drivingResult, let request = state.routeRequest else {
            if state.errorMessage != AppErrorPresentation.notAuthorized {
                state.errorMessage = "Calculate and review a route before starting."
            }
            return
        }
        guard state.routeStartConfirmed else {
            state.errorMessage = "Confirm that the route starts at the selected origin before starting."
            return
        }
        guard plan.policy.simulationAuthorized, result.timeline.source == .generatedDriving else {
            state.errorMessage = AppErrorPresentation.notAuthorized
            return
        }
        await refreshSnapshot()
        guard state.routePlan == plan, state.drivingResult == result, state.routeRequest == request,
              state.routeStartConfirmed, state.mode == .drive else { return }
        guard canStartNewSession() else { return }
        guard executionAllowsStart() else { return }
        guard prepareRecoveryMarkerForDeviceStart() else { return }

        sessionEpoch &+= 1
        let epoch = sessionEpoch
        nextOperationID &+= 1
        let operationID = nextOperationID
        activeDrivingOperationID = operationID
        state.isStarting = true
        state.errorMessage = nil
        state.clearOutcomeMessage = nil

        do {
            let timeline = try Self.scaledTimeline(result.timeline, by: speedMultiplier)
            try await dependencies.session.start(timeline, playbackRate: 1)
            guard epoch == sessionEpoch, activeDrivingOperationID == operationID else { return }
            let snapshot = await dependencies.session.snapshot()
            guard epoch == sessionEpoch, activeDrivingOperationID == operationID else { return }
            state.session = snapshot
            state.activeSessionKind = isInactive(snapshot.phase) ? .none : .driving
            if !isInactive(snapshot.phase) {
                state.activeRouteRequest = request
                state.activeRoutePlan = plan
                state.activeTimeline = timeline
                state.activeTimelineRevision = snapshot.timelineRevision
                state.activePlaybackRate = speedMultiplier
                if state.trafficRefreshOptIn {
                    refreshCoordinator?.start(route: plan, request: request, sessionGeneration: snapshot.generation, timeline: timeline, revision: snapshot.timelineRevision)
                }
            }
        } catch {
            guard epoch == sessionEpoch, activeDrivingOperationID == operationID else { return }
            await refreshSnapshot()
            guard epoch == sessionEpoch, activeDrivingOperationID == operationID else { return }
            state.errorMessage = AppErrorPresentation.message(for: error)
        }
        if epoch == sessionEpoch, activeDrivingOperationID == operationID {
            state.isStarting = false
            activeDrivingOperationID = nil
        }
    }

    private static func scaledTimeline(_ timeline: Timeline, by rate: Double) throws -> Timeline {
        guard rate != 1.0 else { return timeline }
        let scaledLegs = try timeline.legs.map { leg in
            let knots = leg.knots.map { knot in
                PlaybackFrame(
                    elapsedSeconds: knot.elapsedSeconds / rate,
                    coordinate: knot.coordinate,
                    distanceMeters: knot.distanceMeters,
                    modeledSpeedMPS: knot.modeledSpeedMPS.map { $0 * rate },
                    modeledCourseDegrees: knot.modeledCourseDegrees
                )
            }
            return try TimelineLeg(knots: knots, sourceGapBeforeSeconds: leg.sourceGapBeforeSeconds)
        }
        return try Timeline(source: timeline.source, legs: scaledLegs)
    }



    public func setTrafficRefreshOptIn(_ enabled: Bool) {
        state.trafficRefreshOptIn = enabled
        if enabled {
            if state.activeSessionKind == .driving, state.session.phase == .running,
               let route = state.activeRoutePlan, let request = state.activeRouteRequest {
                refreshCoordinator?.start(route: route, request: request, sessionGeneration: state.session.generation, timeline: state.activeTimeline, revision: state.activeTimelineRevision)
            }
        } else {
            refreshCoordinator?.stop()
        }
    }

    public func sceneDidBecomeInactive() {
        refreshCoordinator?.pause()
    }

    public func sceneDidBecomeActive() async {
        await refreshSnapshot()
        await refreshTrafficFreshness()
        if state.activeSessionKind == .driving, state.session.phase == .running {
            refreshCoordinator?.resume()
        }
    }

    public func pause() async {
        refreshCoordinator?.pause()
        await dependencies.session.pause()
        await refreshSnapshot()
    }

    public func resume() async {
        do {
            try await dependencies.session.resume()
            refreshCoordinator?.resume()
            await refreshSnapshot()
        } catch {
            state.errorMessage = AppErrorPresentation.message(for: error)
        }
    }

    public func confirmNextLeg() async {
        do {
            try await dependencies.session.confirmNextLeg()
            await refreshSnapshot()
        } catch {
            state.errorMessage = AppErrorPresentation.message(for: error)
        }
    }

    public func recordOriginalTrueCoordinate(_ coordinate: Coordinate) {
        if isInactive(state.session.phase) || state.originalTrueCoordinate == nil {
            state.originalTrueCoordinate = coordinate
        }
    }

    public func driveBackToOriginalLocation() async {
        guard !state.isStarting, !state.isStopping else { return }
        guard let origin = state.session.planned?.coordinate ?? state.holdCoordinate else {
            await stop()
            return
        }
        guard let home = state.originalTrueCoordinate else {
            state.errorMessage = "Original GPS location is unavailable."
            return
        }
        if origin.distance(to: home) <= 25 {
            await stop()
            return
        }

        sessionEpoch &+= 1
        let epoch = sessionEpoch
        nextOperationID &+= 1
        let operationID = nextOperationID
        activeDrivingOperationID = operationID
        refreshCoordinator?.stop()
        state.isStarting = true
        state.errorMessage = nil
        state.clearOutcomeMessage = nil

        do {
            let request = RouteRequest(origin: origin, destination: home)
            let plan = try await dependencies.routing.route(request)
            guard epoch == sessionEpoch, activeDrivingOperationID == operationID else { return }
            guard plan.policy.simulationAuthorized else { throw ContractError.notAuthorized }
            let profile = try VehicleProfile()
            let result = try dependencies.driving.compile(route: plan, profile: profile)
            guard epoch == sessionEpoch, activeDrivingOperationID == operationID else { return }

            let stopOutcome = await dependencies.session.stopAndClear()
            guard epoch == sessionEpoch, activeDrivingOperationID == operationID else { return }
            if stopOutcome == .unknown {
                await refreshSnapshot()
                state.isStarting = false
                activeDrivingOperationID = nil
                return
            }

            try await dependencies.session.start(result.timeline, playbackRate: 1.0)
            guard epoch == sessionEpoch, activeDrivingOperationID == operationID else { return }
            let snapshot = await dependencies.session.snapshot()
            guard epoch == sessionEpoch, activeDrivingOperationID == operationID else { return }
            state.session = snapshot
            state.activeSessionKind = isInactive(snapshot.phase) ? .none : .driving
            state.activeTimeline = isInactive(snapshot.phase) ? nil : result.timeline
            state.activeTimelineRevision = snapshot.timelineRevision
            state.activePlaybackRate = 1.0
            state.activeRouteRequest = request
            state.activeRoutePlan = plan
            state.gpxApproachRoute = []
            state.gpxReturnRoute = plan.vertices
            state.isDrivingBackToOrigin = !isInactive(snapshot.phase)
        } catch {
            guard epoch == sessionEpoch, activeDrivingOperationID == operationID else { return }
            await refreshSnapshot()
            guard epoch == sessionEpoch, activeDrivingOperationID == operationID else { return }
            state.errorMessage = AppErrorPresentation.message(for: error)
        }
        if epoch == sessionEpoch, activeDrivingOperationID == operationID {
            state.isStarting = false
            activeDrivingOperationID = nil
        }
    }

    public func stop() async {
        guard !state.isStopping else { return }
        guard state.canStopOrRecoverSession else { return }
        sessionEpoch &+= 1
        let epoch = sessionEpoch
        draftEpoch &+= 1
        activeHoldOperationID = nil
        activeDrivingOperationID = nil
        refreshCoordinator?.stop()
        activeGPXOperationID = nil
        cancelImportAndCompileWorkers()
        cancelRouteOperations()
        state.isStarting = false
        state.isImportingGPX = false
        state.isCompilingGPX = false
        state.isStopping = true
        state.errorMessage = nil

        let outcome = await dependencies.session.stopAndClear()
        let snapshot = await dependencies.session.snapshot()
        guard epoch == sessionEpoch else { return }
        state.session = snapshot
        state.activeSessionKind = .none
        state.activeTimeline = nil
        state.isDrivingBackToOrigin = false
        state.gpxReturnRoute = []
        refreshCoordinator?.stop()
        state.activeRouteRequest = nil
        state.activeRoutePlan = nil
        state.clearOutcomeMessage = AppErrorPresentation.stopOutcomeMessage(outcome)
        reconcileRecoveryMarkerAfterStop(outcome)
        state.isStopping = false
    }

    public func refreshSnapshot() async {
        snapshotRefreshEpoch &+= 1
        let refreshEpoch = snapshotRefreshEpoch
        let epoch = sessionEpoch
        let snapshot = await dependencies.session.snapshot()
        guard refreshEpoch == snapshotRefreshEpoch, epoch == sessionEpoch else { return }
        if state.hostRelayConnected,
           snapshot.message == HostRelayClient.unavailableSnapshotMessage {
            state.hostRelayReachable = false
            return
        }
        state.hostRelayReachable = true
        state.session = snapshot
        if state.isDrivingBackToOrigin && snapshot.phase == .holding {
            state.isDrivingBackToOrigin = false
            await stop()
            return
        }
        if isRealDeviceExecution, (snapshot.phase == .unknown || snapshot.stopOutcome == .unknown) {
            state.recoveryRestoreRequired = true
        }
        if let refreshCoordinator {
            if let updatedRoute = refreshCoordinator.updatedRoutePlan, state.activeSessionKind == .driving {
                state.activeRoutePlan = updatedRoute
                if let timeline = refreshCoordinator.updatedTimeline, let revision = refreshCoordinator.updatedRevision {
                    state.activeTimeline = timeline
                    state.activeTimelineRevision = revision
                }
            }
            switch refreshCoordinator.status {
            case .inactive, .scheduled:
                break
            case .refreshed(let retrievedAt):
                if !state.routeDataIsSynthetic {
                    state.trafficPresentation = .estimated(retrievedAt: retrievedAt)
                    state.trafficAcceptedMonotonicNanoseconds = refreshCoordinator.lastAcceptedMonotonicNanoseconds
                }
            case .stale:
                state.trafficPresentation = .stale
            case .routeChanged:
                state.trafficPresentation = .stale
                state.noticeMessage = "Route changed; select a new route to reroute."
            }
        }
        if snapshot.phase == .idle || snapshot.phase == .stopped || snapshot.phase == .unknown {
            state.activeSessionKind = .none
        }
        await refreshTrafficFreshness()
    }

    private func canStartNewSession() -> Bool {
        guard !state.isStarting, !state.isStopping, state.activeSessionKind == .none else {
            state.errorMessage = AppErrorPresentation.activeSession
            return false
        }
        guard !state.hasUnresolvedUnknownStop else {
            state.errorMessage = AppErrorPresentation.unresolvedUnknown
            return false
        }
        guard state.session.phase == .idle || state.session.phase == .stopped else {
            state.errorMessage = AppErrorPresentation.activeSession
            return false
        }
        if isRealDeviceExecution, state.recoveryRestoreRequired {
            state.errorMessage = AppErrorPresentation.recoveryRequired
            return false
        }
        return true
    }

    private func executionAllowsStart() -> Bool {
        switch state.executionMode {
        case .deviceUnavailable:
            state.errorMessage = AppErrorPresentation.unavailableDevice
            return false
        case .deviceValidation(let consented):
            guard consented else {
                state.errorMessage = AppErrorPresentation.operatorConsentRequired
                return false
            }
            return true
        case .preview, .deviceEnabled:
            return true
        }
    }

    private var isRealDeviceExecution: Bool {
        switch state.executionMode {
        case .deviceEnabled:
            return true
        case .deviceValidation(let consented):
            return consented
        case .preview, .deviceUnavailable:
            return false
        }
    }

    private func prepareRecoveryMarkerForDeviceStart() -> Bool {
        guard isRealDeviceExecution else { return true }
        guard let recoveryStore else {
            state.recoveryMarker = .unreadable
            state.recoveryRestoreRequired = true
            state.errorMessage = AppErrorPresentation.recoveryStoreUnavailable
            return false
        }
        do {
            try recoveryStore.setRecoveryRequired(true)
            state.recoveryMarker = .required
            return true
        } catch {
            state.recoveryMarker = .writeFailed
            state.recoveryRestoreRequired = true
            state.errorMessage = AppErrorPresentation.recoveryStoreUnavailable
            return false
        }
    }

    private func reconcileRecoveryMarkerAfterStop(_ outcome: StopOutcome) {
        guard isRealDeviceExecution else { return }
        switch outcome {
        case .serviceAcknowledged:
            guard let recoveryStore else {
                state.recoveryMarker = .unreadable
                state.recoveryRestoreRequired = true
                return
            }
            do {
                try recoveryStore.setRecoveryRequired(false)
                state.recoveryMarker = .absent
                state.recoveryRestoreRequired = false
            } catch {
                state.recoveryMarker = .writeFailed
                state.recoveryRestoreRequired = true
                state.errorMessage = AppErrorPresentation.recoveryStoreUnavailable
            }
        case .unknown:
            state.recoveryRestoreRequired = true
        case .previewStopped, .notActive:
            break
        }
    }

    private func cancelDraftOperations() {
        draftEpoch &+= 1
        cancelImportAndCompileWorkers()
        cancelRouteOperations()
        state.isImportingGPX = false
        state.isCompilingGPX = false
    }

    private func cancelImportAndCompileWorkers() {
        importWorker?.cancel()
        compileWorker?.cancel()
        importWorker = nil
        compileWorker = nil
    }

    private func cancelRouteOperations() {
        routeEpoch &+= 1
        activeRouteOperationID = nil
        routeProviderWorker?.cancel()
        routeCompileWorker?.cancel()
        routeProviderWorker = nil
        routeCompileWorker = nil
        state.isCalculatingRoute = false
        state.isCompilingRoute = false
    }

    private func refreshTrafficFreshness() async {
        guard let freshnessClock, let accepted = state.trafficAcceptedMonotonicNanoseconds else { return }
        let now = await freshnessClock.nowNanoseconds()
        let age = now >= accepted ? now - accepted : 0
        if age > 360_000_000_000 {
            state.trafficPresentation = .stale
        }
    }

    private func trafficPresentation(for plan: RoutePlan) -> TrafficPresentation {
        if state.routeDataIsSynthetic { return .synthetic }
        if plan.annotations.isEmpty || plan.annotations.contains(where: { $0.provenance == .unknown }) {
            return .unavailable
        }
        if plan.annotations.allSatisfy({ $0.provenance == .estimatedTraffic }) {
            return .estimated(retrievedAt: plan.retrievedAt)
        }
        return .modeled
    }

    private func isInactive(_ phase: SessionPhase) -> Bool {
        phase == .idle || phase == .stopped || phase == .unknown
    }

    private static func isValidGPXSpeed(_ speed: Double) -> Bool {
        speed.isFinite && speed > 0 && speed <= 100
    }
}

public enum CoordinateTextParser {
    public static func parse(latitudeText: String, longitudeText: String) throws -> Coordinate {
        let latitudeToken = latitudeText.trimmingCharacters(in: .whitespacesAndNewlines)
        let longitudeToken = longitudeText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !latitudeToken.isEmpty, !longitudeToken.isEmpty else { throw CoordinateInputError.incomplete }
        guard !latitudeToken.contains(","), !longitudeToken.contains(","),
              !latitudeToken.contains(where: \.isWhitespace), !longitudeToken.contains(where: \.isWhitespace),
              let latitude = Double(latitudeToken), let longitude = Double(longitudeToken) else {
            throw CoordinateInputError.invalidDecimal
        }
        do {
            return try Coordinate(latitude: latitude, longitude: longitude)
        } catch {
            throw CoordinateInputError.invalidCoordinate
        }
    }
}
