import Foundation
import Observation
import LocationContracts

@MainActor
@Observable
public final class LocationLabModel {
    public private(set) var state: AppState

    @ObservationIgnored private let dependencies: AppDependencies
    @ObservationIgnored private var sessionEpoch: UInt64 = 0
    @ObservationIgnored private var nextOperationID: UInt64 = 0
    @ObservationIgnored private var activeHoldOperationID: UInt64?

    public init(dependencies: AppDependencies, executionMode: ExecutionMode = .preview, mode: AppMode = .hold) {
        self.dependencies = dependencies
        self.state = AppState(mode: mode, executionMode: executionMode)
    }

    public func selectMode(_ mode: AppMode) {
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
        if case .deviceUnavailable = state.executionMode {
            state.errorMessage = AppErrorPresentation.unavailableDevice
            return
        }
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
        activeHoldOperationID = nil
        state.isStarting = false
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

    private func isInactive(_ phase: SessionPhase) -> Bool {
        phase == .idle || phase == .stopped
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
