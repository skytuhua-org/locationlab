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
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                Label("Hold Location", systemImage: "mappin.and.ellipse")
                    .font(.subheadline.weight(.semibold))
                Spacer(minLength: 8)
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
                } else {
                    Text("Tap map or search")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.secondary)
                }
            }

            PlaceSearchField(inputIdentifier: "place-search-input", submitIdentifier: "place-search-submit") { coordinate in
                setCoordinate(coordinate)
            }

            Button {
                useCurrentLocation()
            } label: {
                Label(isResolvingCurrentLocation ? "Finding current location…" : "Use Current Location", systemImage: "location.fill")
                    .font(.subheadline.weight(.semibold))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 7)
            }
            .buttonStyle(.bordered)
            .buttonBorderShape(.roundedRectangle(radius: 12))
            .disabled(isResolvingCurrentLocation)
            .accessibilityIdentifier("use-current-hold-location")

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
                let coordinate = try await currentLocationService.coordinate()
                setCoordinate(coordinate)
                currentLocationMessage = "Using your current location as the hold pin."
            } catch {
                currentLocationMessage = "Current location is unavailable. You can tap the map or search instead."
            }
        }
    }
}
