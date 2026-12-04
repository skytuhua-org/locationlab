import Foundation
import Observation
import LocationContracts

@MainActor
@Observable
public final class LocationLabModel {
    public static let maximumGPXImportBytes = 25 * 1024 * 1024

    public private(set) var state: AppState

    @ObservationIgnored private let dependencies: AppDependencies
    @ObservationIgnored private var sessionEpoch: UInt64 = 0
    @ObservationIgnored private var draftEpoch: UInt64 = 0
    @ObservationIgnored private var nextOperationID: UInt64 = 0
    @ObservationIgnored private var activeHoldOperationID: UInt64?
    @ObservationIgnored private var activeGPXOperationID: UInt64?
    @ObservationIgnored private var importWorker: Task<GPXDocument, Error>?
    @ObservationIgnored private var compileWorker: Task<Timeline, Error>?

    public init(dependencies: AppDependencies, executionMode: ExecutionMode = .preview, mode: AppMode = .hold) {
        self.dependencies = dependencies
        self.state = AppState(mode: mode, executionMode: executionMode)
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
        } catch {
            guard epoch == sessionEpoch, activeHoldOperationID == operationID else { return }
            state.errorMessage = AppErrorPresentation.message(for: error)
        }
        if epoch == sessionEpoch, activeHoldOperationID == operationID {
            state.isStarting = false
            activeHoldOperationID = nil
        }
    }

    public func importGPX(_ data: Data) async {
        guard data.count <= Self.maximumGPXImportBytes else {
            state.errorMessage = "GPX files larger than 25 MiB are not supported."
            return
        }

        cancelImportAndCompileWorkers()
        draftEpoch &+= 1
        let epoch = draftEpoch
        state.isImportingGPX = true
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
            let document = try await worker.value
            guard epoch == draftEpoch else { return }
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
        compileWorker?.cancel()
        state.selectedGPXTrackIndex = index
        state.compiledGPXTimeline = nil
        state.errorMessage = nil
    }

    public func selectWaypoint(index: Int) {
        guard let document = state.gpxDocument, document.waypoints.indices.contains(index) else {
            state.errorMessage = "Choose an available imported waypoint."
            return
        }
        state.holdCoordinate = document.waypoints[index].coordinate
        state.mode = .hold
        state.errorMessage = nil
    }

    public func compileGPX(mode: GPXTimingMode, gapPolicy: GapPolicy) async {
        if case .constantSpeed(let speed) = mode, !Self.isValidGPXSpeed(speed) {
            state.errorMessage = "Enter a finite generated speed greater than zero meters per second."
            return
        }
        guard let document = state.gpxDocument,
              let trackIndex = state.selectedGPXTrackIndex,
              document.tracks.indices.contains(trackIndex) else {
            state.errorMessage = "Choose an imported track before compiling replay timing."
            return
        }

        compileWorker?.cancel()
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
            case .constantSpeed(let speed):
                timeline = try compiler.compileConstantSpeed(track, metersPerSecond: speed, gapPolicy: gapPolicy)
            }
            try Task.checkCancellation()
            return timeline
        }
        compileWorker = worker

        do {
            let timeline = try await worker.value
            guard epoch == draftEpoch else { return }
            state.compiledGPXTimeline = timeline
            state.canUseGeneratedTiming = missingTimestamp
        } catch {
            guard epoch == draftEpoch else { return }
            state.compiledGPXTimeline = nil
            if missingTimestamp, case .recorded = mode {
                state.canUseGeneratedTiming = true
                state.errorMessage = "Recorded timing is unavailable. Choose constant-speed generated timing instead."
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

    public func startGPX(playbackRate: Double) async {
        guard playbackRate.isFinite, (0.25...4).contains(playbackRate) else {
            state.errorMessage = "Playback rate must be finite and between 0.25x and 4x."
            return
        }
        await refreshSnapshot()
        guard canStartNewSession() else { return }
        guard executionAllowsStart() else { return }
        guard let timeline = state.compiledGPXTimeline else {
            state.errorMessage = "Compile the selected GPX timing before starting replay."
            return
        }
        guard timeline.source == .recordedGPX || timeline.source == .generatedGPX else {
            state.errorMessage = AppErrorPresentation.invalidInput
            return
        }

        sessionEpoch &+= 1
        let epoch = sessionEpoch
        nextOperationID &+= 1
        let operationID = nextOperationID
        activeGPXOperationID = operationID
        state.isStarting = true
        state.errorMessage = nil
        state.clearOutcomeMessage = nil

        do {
            try await dependencies.session.start(timeline, playbackRate: playbackRate)
            guard epoch == sessionEpoch, activeGPXOperationID == operationID else { return }
            let snapshot = await dependencies.session.snapshot()
            guard epoch == sessionEpoch, activeGPXOperationID == operationID else { return }
            state.session = snapshot
            state.activeSessionKind = isInactive(snapshot.phase) ? .none : .gpx
        } catch {
            guard epoch == sessionEpoch, activeGPXOperationID == operationID else { return }
            state.errorMessage = AppErrorPresentation.message(for: error)
        }
        if epoch == sessionEpoch, activeGPXOperationID == operationID {
            state.isStarting = false
            activeGPXOperationID = nil
        }
    }

    public func pause() async {
        await dependencies.session.pause()
        await refreshSnapshot()
    }

    public func resume() async {
        do {
            try await dependencies.session.resume()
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

    public func stop() async {
        sessionEpoch &+= 1
        draftEpoch &+= 1
        activeHoldOperationID = nil
        activeGPXOperationID = nil
        cancelImportAndCompileWorkers()
        state.isStarting = false
        state.isImportingGPX = false
        state.isCompilingGPX = false
        state.isStopping = true
        state.errorMessage = nil

        let outcome = await dependencies.session.stopAndClear()
        let snapshot = await dependencies.session.snapshot()
        state.session = snapshot
        state.activeSessionKind = .none
        state.clearOutcomeMessage = AppErrorPresentation.stopOutcomeMessage(outcome)
        state.isStopping = false
    }

    public func refreshSnapshot() async {
        let snapshot = await dependencies.session.snapshot()
        state.session = snapshot
        if snapshot.phase == .idle || snapshot.phase == .stopped || snapshot.phase == .unknown {
            state.activeSessionKind = .none
        }
    }

    private func canStartNewSession() -> Bool {
        guard state.activeSessionKind == .none else {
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
        return true
    }

    private func executionAllowsStart() -> Bool {
        if case .deviceUnavailable = state.executionMode {
            state.errorMessage = AppErrorPresentation.unavailableDevice
            return false
        }
        return true
    }

    private func cancelDraftOperations() {
        draftEpoch &+= 1
        cancelImportAndCompileWorkers()
        state.isImportingGPX = false
        state.isCompilingGPX = false
    }

    private func cancelImportAndCompileWorkers() {
        importWorker?.cancel()
        compileWorker?.cancel()
        importWorker = nil
        compileWorker = nil
    }

    private func isInactive(_ phase: SessionPhase) -> Bool {
        phase == .idle || phase == .stopped
    }

    private static func isValidGPXSpeed(_ speed: Double) -> Bool {
        speed.isFinite && speed > 0
    }
}

enum CoordinateTextParser {
    static func parse(latitudeText: String, longitudeText: String) throws -> Coordinate {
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
