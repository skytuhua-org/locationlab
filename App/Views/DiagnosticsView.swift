import SwiftUI
import LocationContracts
import AppModel

struct DiagnosticsView: View {
    @Environment(\.dismiss) private var dismiss

    let model: LocationLabModel
    var isSearchingHostRelay = false
    @State private var hostRelayHost = ""
    @State private var hostRelayPort = ""
    @State private var hostRelayToken = ""
    @State private var isManualExpanded = false

    var body: some View {
        NavigationStack {
            List {
                Section("Mac") {
                    LabeledContent("Status", value: relayStatus)
                    DisclosureGroup("Manual", isExpanded: $isManualExpanded) {
                        TextField("Host address", text: $hostRelayHost)
                            .keyboardType(.URL)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                        TextField("Port", text: $hostRelayPort)
                            .keyboardType(.numberPad)
                        SecureField("Token", text: $hostRelayToken)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                        HStack(spacing: 12) {
                            Button(model.state.hostRelayConnected ? "Reconnect" : "Connect") {
                                let settings = HostRelaySettings(host: hostRelayHost, port: hostRelayPort, token: hostRelayToken)
                                Task {
                                    if await model.connectHostRelay(host: settings.host, portText: settings.port, token: settings.token) {
                                        HostRelaySettingsStore.save(settings)
                                    }
                                }
                            }
                            .buttonStyle(.borderedProminent)
                            .disabled(model.state.isConfiguringHostRelay)

                            if model.state.hostRelayConnected {
                                Button("Disconnect", role: .destructive) {
                                    Task { _ = await model.disconnectHostRelay() }
                                }
                                .buttonStyle(.bordered)
                                .disabled(model.state.isConfiguringHostRelay)
                            }

                            if model.state.isConfiguringHostRelay {
                                ProgressView()
                                Text("Connecting…")
                                    .font(.footnote)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        if let errorMessage = model.state.errorMessage {
                            Label(errorMessage, systemImage: "exclamationmark.triangle.fill")
                                .font(.footnote)
                                .foregroundStyle(.red)
                        } else if let noticeMessage = model.state.noticeMessage {
                            Label(noticeMessage, systemImage: "checkmark.circle.fill")
                                .font(.footnote)
                                .foregroundStyle(.green)
                        }
                    }
                }

                Section("Status") {
                    LabeledContent("Backend", value: executionTitle)
                    if let planned = model.state.session.planned {
                        LabeledContent("Planned", value: Self.format(planned.coordinate))
                    }
                    if let acknowledged = model.state.session.lastAcknowledgedCoordinate {
                        LabeledContent("Acknowledged", value: Self.format(acknowledged))
                    }
                    if let message = model.state.session.message {
                        LabeledContent("Runtime", value: message)
                    }
                }

                if model.state.recoveryRestoreRequired {
                    Section("Recovery") {
                        Label("Previous device session unresolved. Use Restore Location to clear it.", systemImage: "exclamationmark.triangle.fill")
                            .font(.footnote)
                            .foregroundStyle(.orange)
                    }
                }
            }
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Done") {
                        dismiss()
                    }
                    .fontWeight(.semibold)
                    .accessibilityIdentifier("settings-done")
                }
            }
            .onAppear {
                let settings = HostRelaySettingsStore.load()
                if hostRelayHost.isEmpty { hostRelayHost = settings.host }
                if hostRelayPort.isEmpty { hostRelayPort = settings.port }
                if hostRelayToken.isEmpty { hostRelayToken = settings.token }
            }
        }
    }

    private static func format(_ coordinate: Coordinate) -> String {
        String(format: "%.5f, %.5f", coordinate.latitude, coordinate.longitude)
    }

    private var executionTitle: String {
        switch model.state.executionMode {
        case .preview:
            return model.state.hostRelayConnected ? "Mac Host Relay" : "Preview"
        case .deviceUnavailable(let reason):
            return reason
        case .deviceEnabled:
            return "Device"
        case .deviceValidation(let consented):
            return consented ? "Validation" : "Validation (consent required)"
        }
    }

    private var relayStatus: String {
        if model.state.hostRelayConnected && !model.state.hostRelayReachable {
            return "Reconnecting to Mac…"
        }
        if model.state.hostRelayConnected { return "Connected" }
        if isSearchingHostRelay { return "Searching…" }
        return "Not set up"
    }
}
