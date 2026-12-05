import SwiftUI
import LocationContracts
import AppModel

struct DiagnosticsView: View {
    let model: LocationLabModel
    @State private var hostRelayHost = ""
    @State private var hostRelayPort = ""
    @State private var hostRelayToken = ""

    var body: some View {
        NavigationStack {
            List {
                Section("Execution") {
                    LabeledContent("Mode", value: executionTitle)
                    LabeledContent("Traffic", value: DiagnosticsView.trafficStatusText(for: model.state.trafficPresentation))
                    if let message = model.state.session.message {
                        LabeledContent("Runtime", value: message)
                    }
                }

                Section("Mac Host Relay") {
                    LabeledContent("Status", value: model.state.hostRelayConnected ? "Connected" : "Off")
                    TextField("Host address", text: $hostRelayHost)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    TextField("Port", text: $hostRelayPort)
                        .keyboardType(.numberPad)
                    SecureField("Token", text: $hostRelayToken)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    HStack {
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
                            Button("Disconnect") {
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
                    Text("Use only on a trusted network. The Mac host terminal shows the current address, port, and token.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }

                Section("Session") {
                    LabeledContent("Planned", value: model.state.session.planned.map { Self.format($0.coordinate) } ?? "None")
                    LabeledContent("Last service acknowledgement", value: model.state.session.lastAcknowledgedCoordinate.map(Self.format) ?? "None")
                    LabeledContent("Observed physical location", value: "Not independently measured")
                }

                if let attribution = model.state.routePlan?.policy.attribution ?? model.state.activeRoutePlan?.policy.attribution {
                    Section("Route Source") {
                        Text(attribution)
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                }

                if model.state.recoveryRestoreRequired {
                    Section("Recovery") {
                        Label("Previous device session unresolved. Use Restore Actual Location to clear it.", systemImage: "exclamationmark.triangle.fill")
                            .font(.footnote)
                            .foregroundStyle(.orange)
                    }
                }

                Section("Measurement & Privacy") {
                    Text("Planned positions are model output. Service acknowledgements are transport results. Observed physical positions require the separate Observer app and are not measured here.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                    Text("A software-simulated source flag can be visible to other applications. Not all applications necessarily accept simulated locations.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                    Text("Pairing credentials, raw provider responses, private GPX contents, and exact private traces are not shown or uploaded.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            }
            .navigationTitle("Status & Diagnostics")
            .navigationBarTitleDisplayMode(.inline)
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
            return model.state.hostRelayConnected ? "Mac host relay; physical result unverified" : "Preview only"
        case .deviceUnavailable(let reason):
            return reason
        case .deviceEnabled:
            return "Device simulation enabled"
        case .deviceValidation(let consented):
            return consented ? "Validation (consented)" : "Validation (consent required)"
        }
    }

    static func trafficStatusText(for presentation: TrafficPresentation) -> String {
        switch presentation {
        case .unavailable:
            return "Traffic: unavailable"
        case .synthetic:
            return "Traffic: synthetic preview, not live"
        case .estimated(let retrievedAt):
            return "Traffic estimate retrieved at \(retrievedAt.formatted(date: .abbreviated, time: .standard)); measurement age is not guaranteed"
        case .stale:
            return "Traffic: stale; last usable estimate retained"
        case .modeled:
            return "Traffic: modeled fallback, not live"
        }
    }
}
