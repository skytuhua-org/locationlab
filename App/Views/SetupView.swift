import SwiftUI
import AppModel

struct SetupView: View {
    @Environment(\.scenePhase) private var scenePhase
    let model: LocationLabModel

    var body: some View {
        VStack(spacing: 0) {
            modeSelector
                .padding(.horizontal)
                .padding(.top, 8)
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    if let error = model.state.errorMessage {
                        Text(error)
                            .font(.footnote)
                            .foregroundStyle(.red)
                            .accessibilityIdentifier("error-message")
                    }
                    if let notice = model.state.noticeMessage {
                        Text(notice)
                            .font(.footnote)
                            .foregroundStyle(.orange)
                            .accessibilityIdentifier("notice-message")
                    }

                    switch model.state.mode {
                    case .hold:
                        HoldView(model: model)
                    case .drive:
                        DrivingView(model: model)
                    case .gpx:
                        GPXImportView(model: model)
                    }

                    statusSection
                    DiagnosticsView(model: model)
                }
                .padding()
            }
            .scrollDismissesKeyboard(.immediately)

            PlaybackPanel(model: model)
                .padding([.horizontal, .bottom])
        }
        .navigationTitle("LocationLab")
        .onChange(of: scenePhase) { _, newPhase in
            switch newPhase {
            case .active:
                Task { await model.sceneDidBecomeActive() }
            case .inactive, .background:
                model.sceneDidBecomeInactive()
            @unknown default:
                model.sceneDidBecomeInactive()
            }
        }
    }

    private var statusSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            switch model.state.executionMode {
            case .preview:
                Label("Preview only", systemImage: "eye")
                    .font(.headline)
                    .accessibilityIdentifier("preview-label")
                Text("No physical device state, permissions, network routing, or current-location access is used on launch.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            case .deviceUnavailable(let reason):
                Label("Device simulation unavailable", systemImage: "exclamationmark.triangle")
                    .font(.headline)
                    .accessibilityIdentifier("device-unavailable-label")
                Text(reason)
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                Text("Use preview mode until signed hardware transport and independent observation gates pass.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            case .deviceEnabled:
                Label("Device simulation enabled", systemImage: "iphone")
                    .font(.headline)
                Text("Physical restoration is never assumed without independent observation.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            case .deviceValidation(let consented):
                Label("Unverified device validation", systemImage: "exclamationmark.shield")
                    .font(.headline)
                    .accessibilityIdentifier("device-validation-label")
                Text(consented ? "Operator consent recorded for this authorized development validation run." : "Explicit operator consent is required before any device operation.")
                    .font(.footnote)
                    .foregroundStyle(.orange)
            }

            if model.state.recoveryRestoreRequired {
                Label("Previous device session unresolved", systemImage: "exclamationmark.triangle.fill")
                    .font(.footnote)
                    .foregroundStyle(.orange)
                    .accessibilityIdentifier("recovery-warning")
                Text("Use Restore Actual Location to clear it. Preview remains synthetic and does not reconcile the device marker.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Label("Device simulation (not verified)", systemImage: "lock.shield")
                .font(.footnote)
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding()
        .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 12))
    }

    private var modeSelector: some View {
        HStack(spacing: 8) {
            modeButton(title: "Hold", mode: .hold, identifier: "mode-hold")
            modeButton(title: "Drive", mode: .drive, identifier: "mode-drive")
            modeButton(title: "GPX", mode: .gpx, identifier: "mode-gpx")
        }
        .frame(maxWidth: .infinity)
    }

    private func modeButton(title: String, mode: AppMode, identifier: String) -> some View {
        Button(title) { model.selectMode(mode) }
            .buttonStyle(.borderedProminent)
            .tint(model.state.mode == mode ? .blue : .gray)
            .accessibilityIdentifier(identifier)
            .frame(maxWidth: .infinity)
    }
}
