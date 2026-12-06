import SwiftUI
import LocationContracts
import AppModel

/// Compact active-session status and controls.
struct PlaybackPanel: View {
    let model: LocationLabModel

    static func shouldDisplay(for state: AppState) -> Bool {
        if state.isStarting || state.isStopping { return true }
        switch state.session.phase {
        case .idle, .stopped:
            return state.clearOutcomeMessage != nil || state.session.phase == .unknown
        default:
            return true
        }
    }

    /// While a session is in progress the dock shows only compact session controls.
    static func ownsSheet(for state: AppState) -> Bool {
        if state.isStarting || state.isStopping { return true }
        switch state.session.phase {
        case .preparing, .holding, .running, .paused, .awaitingBoundaryConfirmation, .reconnecting, .stopping:
            return true
        case .idle, .stopped, .unknown:
            return false
        }
    }

    static func phaseTitle(for state: AppState) -> String {
        switch state.session.phase {
        case .idle: return "Idle"
        case .preparing: return "Preparing"
        case .holding: return state.activeSessionKind == .driving ? "Arrived" : "Holding"
        case .running: return state.isDrivingBackToOrigin ? "Driving back" : "Running"
        case .paused: return "Paused"
        case .awaitingBoundaryConfirmation: return "Segment boundary"
        case .reconnecting: return "Reconnecting"
        case .stopping: return "Stopping"
        case .stopped:
            switch state.session.stopOutcome {
            case .serviceAcknowledged, .notActive:
                return "Location restored"
            case .previewStopped:
                return "Preview stopped"
            case .unknown, nil:
                return "Stopped"
            }
        case .unknown: return "State unknown"
        }
    }

    private var phase: SessionPhase { model.state.session.phase }

    private var showsProgress: Bool {
        phase == .running || phase == .paused || phase == .awaitingBoundaryConfirmation
    }

    private var canDriveBackToOrigin: Bool {
        guard !model.state.isDrivingBackToOrigin,
              model.state.originalTrueCoordinate != nil else { return false }
        switch phase {
        case .holding, .running, .paused, .awaitingBoundaryConfirmation:
            return true
        default:
            return false
        }
    }

    private var showsStop: Bool {
        model.state.isStopping || model.state.canStopOrRecoverSession
    }

    private var isPreviewExecution: Bool {
        guard !model.state.hostRelayConnected else { return false }
        return model.state.session.isPreviewOnly || model.state.executionMode == .preview
    }

    var body: some View {
        if Self.shouldDisplay(for: model.state) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 6) {
                    Image(systemName: phaseIcon)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(phaseTint)
                    Text(Self.phaseTitle(for: model.state))
                        .font(.subheadline.weight(.semibold))
                        .lineLimit(1)
                        .accessibilityIdentifier("session-phase")

                    if showsProgress {
                        Spacer(minLength: 4)
                        progressSummary
                    } else {
                        Spacer(minLength: 0)
                    }
                }

                if model.state.hostRelayConnected && !model.state.hostRelayReachable {
                    Label("Reconnecting to Mac…", systemImage: "arrow.triangle.2.circlepath")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .accessibilityIdentifier("host-relay-reconnecting")
                }

                if model.state.session.stopOutcome == .unknown,
                   let outcome = model.state.clearOutcomeMessage {
                    Text(outcome)
                        .font(.caption)
                        .foregroundStyle(.orange)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("clear-outcome")
                }

                if showsProgress || showsStop {
                    HStack(spacing: 8) {
                        if phase == .running {
                            LabSecondaryActionButton(title: "Pause", systemImage: "pause.fill", identifier: "pause-session") {
                                Task { await model.pause() }
                            }
                        } else if phase == .paused {
                            LabSecondaryActionButton(title: "Resume", systemImage: "play.fill", identifier: "resume-session") {
                                Task { await model.resume() }
                            }
                        } else if phase == .awaitingBoundaryConfirmation {
                            LabSecondaryActionButton(title: "Continue", systemImage: "forward.end.fill", identifier: "confirm-boundary") {
                                Task { await model.confirmNextLeg() }
                            }
                        }

                        if showsStop {
                            if canDriveBackToOrigin {
                                LabSecondaryActionButton(
                                    title: "Drive Back",
                                    systemImage: "arrow.uturn.backward",
                                    tint: .orange,
                                    isDisabled: model.state.isStarting || model.state.isStopping,
                                    identifier: "drive-back-origin"
                                ) {
                                    Task { await model.driveBackToOriginalLocation() }
                                }
                            }

                            LabPrimaryActionButton(
                                title: isPreviewExecution ? "Stop" : "Restore Location",
                                systemImage: "stop.fill",
                                tint: isPreviewExecution ? .blue : .red,
                                isLoading: model.state.isStopping,
                                isDisabled: model.state.isStopping || !model.state.canStopOrRecoverSession,
                                identifier: "stop-session"
                            ) {
                                Task { await model.stop() }
                            }
                        }
                    }
                }
            }
        }
    }

    private var progressSummary: some View {
        HStack(spacing: 5) {
            if abs(model.state.activePlaybackRate - 1.0) > 0.01 {
                Text(LabDurationFormat.multiplier(model.state.activePlaybackRate))
                    .font(.caption2.weight(.bold).monospacedDigit())
                    .foregroundStyle(.blue)
                    .padding(.horizontal, 5)
                    .padding(.vertical, 1)
                    .background(Color.blue.opacity(0.14), in: Capsule())
            }
            if let remaining = model.state.activeWallClockRemainingSeconds {
                Text("ETA \(LabDurationFormat.shortDuration(remaining))")
                    .accessibilityLabel(String(format: "Remaining active time: %.0f s", remaining))
                    .accessibilityIdentifier("remaining-active-time")
            } else {
                Text("\(String(format: "%.0f", model.state.session.legElapsedSeconds))s")
            }
            Text("·")
            if let speed = playbackSpeedMPS {
                Text(String(format: "%.0f km/h", speed * 3.6))
                    .accessibilityLabel(String(format: "Modeled speed: %.0f km/h", speed * 3.6))
            } else {
                Text("—")
                    .accessibilityLabel("Modeled speed: unavailable")
            }
        }
        .font(.caption.monospacedDigit())
        .foregroundStyle(.secondary)
        .lineLimit(1)
        .minimumScaleFactor(0.75)
    }

    private var playbackSpeedMPS: Double? {
        let session = model.state.session
        if let speed = session.planned?.modeledSpeedMPS {
            return speed
        }
        return model.state.activeTimeline?.presentationSpeedMPS(
            for: session.planned,
            legIndex: session.legIndex
        )
    }

    private var phaseIcon: String {
        switch phase {
        case .running: return "play.circle.fill"
        case .paused: return "pause.circle.fill"
        case .unknown: return "exclamationmark.triangle.fill"
        case .awaitingBoundaryConfirmation: return "arrow.triangle.branch"
        case .holding: return "mappin.circle.fill"
        case .stopped:
            switch model.state.session.stopOutcome {
            case .serviceAcknowledged, .previewStopped, .notActive:
                return "checkmark.circle.fill"
            case .unknown, nil:
                return "location.circle.fill"
            }
        default: return "location.circle.fill"
        }
    }

    private var phaseTint: Color {
        switch phase {
        case .running: return .green
        case .paused, .awaitingBoundaryConfirmation, .unknown: return .orange
        case .holding: return .blue
        case .stopped:
            switch model.state.session.stopOutcome {
            case .serviceAcknowledged, .previewStopped, .notActive:
                return .green
            case .unknown, nil:
                return .secondary
            }
        default: return .secondary
        }
    }
}
