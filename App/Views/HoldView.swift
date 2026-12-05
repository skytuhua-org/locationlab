import SwiftUI
import LocationContracts
import AppModel

struct HoldView: View {
    let model: LocationLabModel
    @Binding var latitudeText: String
    @Binding var longitudeText: String

    @State private var currentLocationService = CurrentLocationService()
    @State private var isResolvingCurrentLocation = false
    @State private var currentLocationMessage: String?

    private var coordinateIsValid: Bool {
        (try? CoordinateTextParser.parse(latitudeText: latitudeText, longitudeText: longitudeText)) != nil
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Label("Hold Location", systemImage: "mappin.and.ellipse")
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)
                Spacer(minLength: 4)
                Button {
                    useCurrentLocation()
                } label: {
                    Label(isResolvingCurrentLocation ? "Locating…" : "Current", systemImage: "location.fill")
                        .font(.caption.weight(.medium))
                        .lineLimit(1)
                }
                .buttonStyle(.bordered)
                .controlSize(.mini)
                .disabled(isResolvingCurrentLocation)
                .accessibilityLabel("Use Current Location")
                .accessibilityIdentifier("use-current-hold-location")
                if !latitudeText.isEmpty || !longitudeText.isEmpty {
                    Button {
                        latitudeText = ""
                        longitudeText = ""
                    } label: {
                        Text("Clear")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 9)
                            .padding(.vertical, 4)
                            .background(Color(.tertiarySystemFill), in: Capsule())
                    }
                    .buttonStyle(.plain)
                }
            }

            PlaceSearchField(inputIdentifier: "place-search-input", submitIdentifier: "place-search-submit") { coordinate in
                setCoordinate(coordinate)
            }

            if let currentLocationMessage {
                Text(currentLocationMessage)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            if coordinateIsValid {
                Label(String(format: "Selected: %.5f, %.5f", Double(latitudeText) ?? 0, Double(longitudeText) ?? 0), systemImage: "mappin.circle.fill")
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(.secondary)
                    .accessibilityIdentifier("selected-hold-coordinate")
            }

            LabPrimaryActionButton(
                title: "Start Hold",
                systemImage: "play.fill",
                tint: .blue,
                isLoading: model.state.isStarting,
                isDisabled: !coordinateIsValid || model.state.isStarting || !model.state.canRequestNewSession,
                identifier: "start-hold"
            ) {
                try? model.setHoldCoordinate(latitudeText: latitudeText, longitudeText: longitudeText)
                Task { await model.startHold() }
            }
        }
    }

    private func setCoordinate(_ coordinate: Coordinate) {
        latitudeText = String(format: "%.6f", coordinate.latitude)
        longitudeText = String(format: "%.6f", coordinate.longitude)
        try? model.setHoldCoordinate(latitudeText: latitudeText, longitudeText: longitudeText)
    }

    private func useCurrentLocation() {
        isResolvingCurrentLocation = true
        currentLocationMessage = nil
        Task {
            defer { isResolvingCurrentLocation = false }
            do {
                let coordinate = try await currentLocationService.coordinate(allowSimulated: model.state.session.phase.allowsSimulatedCurrentLocation)
                setCoordinate(coordinate)
                currentLocationMessage = nil
            } catch {
                currentLocationMessage = "Current location unavailable; tap the map or search."
            }
        }
    }
}
