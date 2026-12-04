import SwiftUI
import AppModel

struct SetupView: View {
    @Environment(\.scenePhase) private var scenePhase
    let model: LocationLabModel

    var body: some View {
        VStack(spacing: 0) {
            VStack(spacing: 6) {
                modeSelector
                compactStatus
                if model.state.recoveryRestoreRequired {
                    VStack(alignment: .leading, spacing: 2) {
                        Label("Previous device session unresolved", systemImage: "exclamationmark.triangle.fill")
                            .foregroundStyle(.orange)
                            .accessibilityIdentifier("recovery-warning")
                        Text("Use Restore Actual Location to clear it.")
                            .foregroundStyle(.secondary)
                    }
                    .font(.caption)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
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
                }
                .padding()
            }

            PlaybackPanel(model: model)
                .padding([.horizontal, .bottom])
        }
        .navigationTitle("LocationLab")
        .navigationBarTitleDisplayMode(.inline)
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

    private var compactStatus: some View {
        HStack(spacing: 8) {
            executionStatus
            Spacer(minLength: 8)
            DiagnosticsView(model: model)
        }
        .font(.caption)
        .foregroundStyle(.secondary)
    }

    @ViewBuilder private var executionStatus: some View {
        switch model.state.executionMode {
        case .preview:
            Label("Preview only", systemImage: "eye")
                .accessibilityIdentifier("preview-label")
        case .deviceUnavailable:
            Label("Device simulation unavailable", systemImage: "exclamationmark.triangle")
                .accessibilityIdentifier("device-unavailable-label")
        case .deviceEnabled:
            Label("Device simulation enabled", systemImage: "iphone")
        case .deviceValidation:
            Label("Unverified device validation", systemImage: "exclamationmark.shield")
                .accessibilityIdentifier("device-validation-label")
        }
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
