import SwiftUI
import LocationContracts
import AppModel

struct PlaybackPanel: View {
    @Environment(\.scenePhase) private var scenePhase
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

    var body: some View {
        if Self.shouldDisplay(for: model.state) {
            LabFloatingCard(cornerRadius: 20) {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 8) {
                        Image(systemName: phaseIcon)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(phaseTint)
                        Text(phaseText)
                            .font(.subheadline.weight(.semibold))
                            .accessibilityIdentifier("session-phase")
                        Spacer()
                        if model.state.session.isPreviewOnly {
                            Text("Preview")
                                .font(.caption2.weight(.semibold))
                                .foregroundStyle(.blue)
                                .padding(.horizontal, 8)
                                .padding(.vertical, 3)
                                .background(.blue.opacity(0.14), in: Capsule())
                        }
                    }

                    VStack(alignment: .leading, spacing: 3) {
                        if let planned = model.state.session.planned {
                            Text("Planned: \(format(coordinate: planned.coordinate))")
                                .font(.caption.monospacedDigit())
                        }
                        if let acknowledged = model.state.session.lastAcknowledgedCoordinate {
                            Text("Last service acknowledgement: \(format(coordinate: acknowledged))")
                                .font(.caption.monospacedDigit())
                        } else {
                            Text("Last service acknowledgement: none")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Text("Observed physical location: not independently measured")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }

                    if model.state.session.phase == .running || model.state.session.phase == .paused || model.state.session.phase == .awaitingBoundaryConfirmation {
                        VStack(alignment: .leading, spacing: 4) {
                            HStack(spacing: 8) {
                                Text("Leg \(model.state.session.legIndex + 1) · \(String(format: "%.0f", model.state.session.legElapsedSeconds)) s")
                                    .font(.caption.weight(.medium).monospacedDigit())
                                Spacer()
                                if let remaining = model.state.activePlaybackRemainingDuration {
                                    Text(String(format: "Remaining active time: %.0f s", remaining))
                                        .font(.caption.weight(.medium).monospacedDigit())
                                        .accessibilityIdentifier("remaining-active-time")
                                }
                            }
                            if let speed = model.state.session.planned?.modeledSpeedMPS {
                                Text(String(format: "Modeled speed: %.1f m/s", speed))
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(.secondary)
                            } else {
                                Text("Modeled speed: unavailable")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 8)
                        .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    }

                    if model.state.session.phase == .awaitingBoundaryConfirmation {
                        Text("Segment ended. Continue to next segment?")
                            .font(.caption.weight(.medium))
                            .foregroundStyle(.orange)
                    }

                    if let outcome = model.state.clearOutcomeMessage {
                        Text(outcome)
                            .font(.caption)
                            .foregroundStyle(model.state.session.stopOutcome == .unknown ? .orange : .secondary)
                            .accessibilityIdentifier("clear-outcome")
                    }

                    HStack(spacing: 8) {
                        Button {
                            Task { await model.pause() }
                        } label: {
                            Label("Pause", systemImage: "pause.fill")
                                .font(.caption.weight(.semibold))
                                .frame(maxWidth: .infinity)
                        }
                        .disabled(model.state.session.phase != .running)
                        .accessibilityIdentifier("pause-session")

                        Button {
                            Task { await model.resume() }
                        } label: {
                            Label("Resume", systemImage: "play.fill")
                                .font(.caption.weight(.semibold))
                                .frame(maxWidth: .infinity)
                        }
                        .disabled(model.state.session.phase != .paused)
                        .accessibilityIdentifier("resume-session")

                        Button {
                            Task { await model.confirmNextLeg() }
                        } label: {
                            Label("Continue", systemImage: "forward.end.fill")
                                .font(.caption.weight(.semibold))
                                .frame(maxWidth: .infinity)
                        }
                        .disabled(model.state.session.phase != .awaitingBoundaryConfirmation)
                        .accessibilityIdentifier("confirm-boundary")
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)

                    LabPrimaryActionButton(
                        title: (model.state.session.isPreviewOnly || model.state.executionMode == .preview) ? "Stop Preview" : "Restore Actual Location",
                        systemImage: "stop.fill",
                        tint: (model.state.session.isPreviewOnly || model.state.executionMode == .preview) ? .blue : .red,
                        isLoading: model.state.isStopping,
                        isDisabled: model.state.isStopping || !model.state.canStopOrRecoverSession,
                        identifier: "stop-session"
                    ) {
                        Task { await model.stop() }
                    }
                }
                .padding(14)
            }
            .task(id: scenePhase) {
                guard scenePhase == .active else { return }
                while !Task.isCancelled {
                    await model.refreshSnapshot()
                    try? await Task.sleep(for: .milliseconds(250))
                }
            }
        }
    }

    private var phaseText: String {
        switch model.state.session.phase {
        case .idle: return "Idle"
        case .preparing: return "Preparing"
        case .holding: return model.state.activeSessionKind == .driving ? "At destination (planned)" : "Holding"
        case .running: return "Running"
        case .paused: return "Paused"
        case .awaitingBoundaryConfirmation: return "Segment boundary"
        case .reconnecting: return "Reconnecting"
        case .stopping: return "Stopping"
        case .stopped: return "Stopped"
        case .unknown: return "State unknown"
        }
    }

    private var phaseIcon: String {
        switch model.state.session.phase {
        case .running: return "play.circle.fill"
        case .paused: return "pause.circle.fill"
        case .unknown: return "exclamationmark.triangle.fill"
        case .awaitingBoundaryConfirmation: return "arrow.triangle.branch"
        case .holding: return "mappin.circle.fill"
        default: return "location.circle.fill"
        }
    }

    private var phaseTint: Color {
        switch model.state.session.phase {
        case .running: return .green
        case .paused, .awaitingBoundaryConfirmation, .unknown: return .orange
        case .holding: return .blue
        default: return .secondary
        }
    }

    private func format(coordinate: Coordinate) -> String {
        String(format: "%.5f, %.5f", coordinate.latitude, coordinate.longitude)
    }
}
