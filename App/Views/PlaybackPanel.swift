import SwiftUI
import LocationContracts
import AppModel

struct PlaybackPanel: View {
    @Environment(\.scenePhase) private var scenePhase
    let model: LocationLabModel

    private var shouldShow: Bool {
        if model.state.isStarting || model.state.isStopping { return true }
        switch model.state.session.phase {
        case .idle, .stopped:
            return model.state.clearOutcomeMessage != nil || model.state.session.phase == .unknown
        default:
            return true
        }
    }

    var body: some View {
        if shouldShow {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Label(phaseText, systemImage: phaseIcon)
                        .font(.headline)
                        .accessibilityIdentifier("session-phase")
                    Spacer()
                    if model.state.session.isPreviewOnly {
                        Text("Preview")
                            .font(.caption)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 3)
                            .background(.blue.opacity(0.15), in: Capsule())
                    }
                }

                if let planned = model.state.session.planned {
                    Text("Planned: \(format(coordinate: planned.coordinate))")
                        .font(.caption)
                }
                if let acknowledged = model.state.session.lastAcknowledgedCoordinate {
                    Text("Last service acknowledgement: \(format(coordinate: acknowledged))")
                        .font(.caption)
                } else {
                    Text("Last service acknowledgement: none")
                        .font(.caption)
                }
                Text("Observed physical location: not independently measured")
                    .font(.caption)
                    .foregroundStyle(.secondary)

                if model.state.session.phase == .running || model.state.session.phase == .paused || model.state.session.phase == .awaitingBoundaryConfirmation {
                    Text("Leg \(model.state.session.legIndex + 1), elapsed \(String(format: "%.0f", model.state.session.legElapsedSeconds)) s. Gaps are not counted as active replay time.")
                        .font(.caption)
                    if let speed = model.state.session.planned?.modeledSpeedMPS {
                        Text(String(format: "Modeled speed: %.1f m/s", speed))
                            .font(.caption)
                    } else {
                        Text("Modeled speed: unavailable").font(.caption)
                    }
                    if let timeline = model.state.activeTimeline,
                       model.state.activeTimelineRevision == model.state.session.timelineRevision,
                       timeline.legs.indices.contains(model.state.session.legIndex) {
                        let elapsed = timeline.legs.prefix(model.state.session.legIndex).reduce(0.0) { $0 + $1.durationSeconds }
                            + model.state.session.legElapsedSeconds
                        Text(String(format: "Remaining active time: %.0f s", max(0, timeline.durationSeconds - elapsed)))
                            .font(.caption)
                    }
                }

                if model.state.session.phase == .awaitingBoundaryConfirmation {
                    Text("Recorded segment ended. Next segment begins at a different position or time. Continue to next segment?")
                        .font(.footnote)
                        .foregroundStyle(.orange)
                }

                if let outcome = model.state.clearOutcomeMessage {
                    Text(outcome)
                        .font(.footnote)
                        .foregroundStyle(model.state.session.stopOutcome == .unknown ? .orange : .secondary)
                        .accessibilityIdentifier("clear-outcome")
                }

                HStack {
                    Button("Pause") { Task { await model.pause() } }
                        .disabled(model.state.session.phase != .running)
                        .accessibilityIdentifier("pause-session")
                    Button("Resume") { Task { await model.resume() } }
                        .disabled(model.state.session.phase != .paused)
                        .accessibilityIdentifier("resume-session")
                    Button("Continue") { Task { await model.confirmNextLeg() } }
                        .disabled(model.state.session.phase != .awaitingBoundaryConfirmation)
                        .accessibilityIdentifier("confirm-boundary")
                }
                .buttonStyle(.bordered)

                Button {
                    Task { await model.stop() }
                } label: {
                    Label((model.state.session.isPreviewOnly || model.state.executionMode == .preview) ? "Stop Preview" : "Restore Actual Location", systemImage: "stop.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint((model.state.session.isPreviewOnly || model.state.executionMode == .preview) ? .blue : .red)
                .disabled(model.state.isStopping)
                .accessibilityIdentifier("stop-session")
            }
            .padding()
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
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
        case .running: return "play.circle"
        case .paused: return "pause.circle"
        case .unknown: return "exclamationmark.triangle"
        case .awaitingBoundaryConfirmation: return "arrow.triangle.branch"
        default: return "location.circle"
        }
    }

    private func format(coordinate: Coordinate) -> String {
        String(format: "%.5f, %.5f", coordinate.latitude, coordinate.longitude)
    }
}
