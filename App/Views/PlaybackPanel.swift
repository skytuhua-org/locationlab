import SwiftUI
import LocationContracts
import AppModel

/// Compact session status and controls embedded at the top of the bottom control sheet.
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

    /// While a session is in progress the sheet shows only session controls; setup content returns once it ends.
    static func ownsSheet(for state: AppState) -> Bool {
        if state.isStarting || state.isStopping { return true }
        switch state.session.phase {
        case .preparing, .holding, .running, .paused, .awaitingBoundaryConfirmation, .reconnecting, .stopping:
            return true
        case .idle, .stopped, .unknown:
            return false
        }
    }

    private var phase: SessionPhase { model.state.session.phase }

    private var showsProgress: Bool {
        phase == .running || phase == .paused || phase == .awaitingBoundaryConfirmation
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
                    Text(phaseText)
                        .font(.subheadline.weight(.semibold))
                        .accessibilityIdentifier("session-phase")
                    Spacer(minLength: 0)
                }

                if showsProgress {
                    progressLine
                }

                if let outcome = model.state.clearOutcomeMessage {
                    Text(outcome)
                        .font(.caption)
                        .foregroundStyle(model.state.session.stopOutcome == .unknown ? .orange : .secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("clear-outcome")
                }

                if showsProgress || showsStop {
                    HStack(spacing: 8) {
                        if phase == .running {
                            secondaryButton(title: "Pause", systemImage: "pause.fill", identifier: "pause-session") {
                                Task { await model.pause() }
                            }
                        } else if phase == .paused {
                            secondaryButton(title: "Resume", systemImage: "play.fill", identifier: "resume-session") {
                                Task { await model.resume() }
                            }
                        } else if phase == .awaitingBoundaryConfirmation {
                            secondaryButton(title: "Continue", systemImage: "forward.end.fill", identifier: "confirm-boundary") {
                                Task { await model.confirmNextLeg() }
                            }
                        }

                        if showsStop {
                            LabPrimaryActionButton(
                                title: isPreviewExecution ? "Stop Preview" : "Restore Actual Location",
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

    private var progressLine: some View {
        HStack(spacing: 6) {
            Text("Leg \(model.state.session.legIndex + 1) · \(String(format: "%.0f", model.state.session.legElapsedSeconds)) s")
            if let remaining = model.state.activePlaybackRemainingDuration {
                Text("·")
                Text(String(format: "%.0f s left", remaining))
                    .accessibilityLabel(String(format: "Remaining active time: %.0f s", remaining))
                    .accessibilityIdentifier("remaining-active-time")
            }
            Text("·")
            if let speed = model.state.session.planned?.modeledSpeedMPS {
                Text(String(format: "%.1f m/s", speed))
                    .accessibilityLabel(String(format: "Modeled speed: %.1f m/s", speed))
            } else {
                Text("Speed n/a")
                    .accessibilityLabel("Modeled speed: unavailable")
            }
            Spacer(minLength: 0)
        }
        .font(.caption.monospacedDigit())
        .foregroundStyle(.secondary)
        .lineLimit(1)
        .minimumScaleFactor(0.8)
    }

    private func secondaryButton(title: String, systemImage: String, identifier: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title, systemImage: systemImage)
                .font(.subheadline.weight(.semibold))
                .frame(maxWidth: .infinity)
                .padding(.vertical, 10)
        }
        .buttonStyle(.bordered)
        .buttonBorderShape(.roundedRectangle(radius: 14))
        .accessibilityIdentifier(identifier)
    }

    private var phaseText: String {
        switch phase {
        case .idle: return "Idle"
        case .preparing: return "Preparing"
        case .holding: return model.state.activeSessionKind == .driving ? "At destination (planned)" : "Holding"
        case .running: return "Running"
        case .paused: return "Paused"
        case .awaitingBoundaryConfirmation: return "Segment boundary"
        case .reconnecting: return "Reconnecting"
        case .stopping: return "Stopping"
        case .stopped:
            switch model.state.session.stopOutcome {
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
