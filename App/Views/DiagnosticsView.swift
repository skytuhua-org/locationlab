import SwiftUI
import AppModel

struct DiagnosticsView: View {
    let model: LocationLabModel
    @State private var isExpanded = true

    var body: some View {
        DisclosureGroup("Diagnostics and limitations", isExpanded: $isExpanded) {
            VStack(alignment: .leading, spacing: 8) {
                Text(trafficText)
                    .accessibilityIdentifier("traffic-status")
                Text("Planned positions are model output. Service acknowledgements are transport results. Observed physical positions require the separate Observer app and are not measured here.")
                Text("A software-simulated source flag can be visible to other applications. Not all applications necessarily accept simulated locations.")
                Text("Pairing credentials, raw provider responses, private GPX contents, and exact private traces are not shown or uploaded.")
                if let message = model.state.session.message {
                    Text("Runtime message: \(message)")
                }
            }
            .font(.caption)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var trafficText: String {
        switch model.state.trafficPresentation {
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
