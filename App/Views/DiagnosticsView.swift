import SwiftUI
import AppModel

struct DiagnosticsView: View {
    let model: LocationLabModel

    var body: some View {
        VStack(alignment: .trailing, spacing: 2) {
            Text(trafficText)
                .accessibilityIdentifier("traffic-status")
            if let message = model.state.session.message {
                Text("Runtime: \(message)")
            }
        }
        .font(.caption)
        .foregroundStyle(.secondary)
        .multilineTextAlignment(.trailing)
    }

    private var trafficText: String {
        switch model.state.trafficPresentation {
        case .unavailable:
            return "Traffic: unavailable"
        case .synthetic:
            return "Traffic: synthetic"
        case .estimated(let retrievedAt):
            return "Traffic estimate: \(retrievedAt.formatted(date: .omitted, time: .shortened))"
        case .stale:
            return "Traffic: stale"
        case .modeled:
            return "Traffic: modeled"
        }
    }
}
