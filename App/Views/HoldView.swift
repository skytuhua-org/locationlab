import SwiftUI
import LocationContracts
import AppModel

struct HoldView: View {
    let model: LocationLabModel
    @Binding var latitudeText: String
    @Binding var longitudeText: String
    var onRequestRecenter: () -> Void = {}

    @State private var currentLocationService = CurrentLocationService()
    @State private var isResolvingCurrentLocation = false
    @State private var currentLocationMessage: String?

    private var selectedCoordinate: Coordinate? {
        try? CoordinateTextParser.parse(latitudeText: latitudeText, longitudeText: longitudeText)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .top, spacing: 6) {
                PlaceSearchField(
                    placeholder: "Search or tap map",
                    inputIdentifier: "place-search-input",
                    submitIdentifier: "place-search-submit"
                ) { coordinate in
                    setCoordinate(coordinate, recenter: true)
                }

                Button {
                    useCurrentLocation()
                } label: {
                    Group {
                        if isResolvingCurrentLocation {
                            ProgressView()
                                .controlSize(.small)
                        } else {
                            Image(systemName: "location.fill")
                                .font(.subheadline.weight(.semibold))
                        }
                    }
                    .foregroundStyle(.blue)
                    .frame(width: 40, height: 40)
                    .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: LabDesign.controlCornerRadius, style: .continuous))
                }
                .buttonStyle(.plain)
                .disabled(isResolvingCurrentLocation)
                .accessibilityLabel("Use Current Location")
                .accessibilityIdentifier("use-current-hold-location")
            }

            if let currentLocationMessage {
                Text(currentLocationMessage)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if let coord = selectedCoordinate {
                HStack(spacing: 6) {
                    Image(systemName: "mappin.circle.fill")
                        .font(.caption)
                        .foregroundStyle(.blue)
                    Text(String(format: "%.5f, %.5f", coord.latitude, coord.longitude))
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .accessibilityIdentifier("selected-hold-coordinate")
                    Spacer(minLength: 4)
                    Button {
                        latitudeText = ""
                        longitudeText = ""
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Clear pin")
                }
            }

            LabPrimaryActionButton(
                title: "Start Hold",
                systemImage: "play.fill",
                tint: .blue,
                isLoading: model.state.isStarting,
                isDisabled: selectedCoordinate == nil || model.state.isStarting || !model.state.canRequestNewSession,
                identifier: "start-hold"
            ) {
                LabDesign.dismissKeyboard()
                try? model.setHoldCoordinate(latitudeText: latitudeText, longitudeText: longitudeText)
                Task { await model.startHold() }
            }
        }
    }

    private func setCoordinate(_ coordinate: Coordinate, recenter: Bool) {
        latitudeText = String(format: "%.6f", coordinate.latitude)
        longitudeText = String(format: "%.6f", coordinate.longitude)
        try? model.setHoldCoordinate(latitudeText: latitudeText, longitudeText: longitudeText)
        if recenter {
            onRequestRecenter()
        }
    }

    private func useCurrentLocation() {
        isResolvingCurrentLocation = true
        currentLocationMessage = nil
        Task {
            defer { isResolvingCurrentLocation = false }
            do {
                let coordinate = try await currentLocationService.coordinate(
                    allowSimulated: model.state.session.phase.allowsSimulatedCurrentLocation
                )
                setCoordinate(coordinate, recenter: true)
                currentLocationMessage = nil
            } catch {
                currentLocationMessage = "Current location unavailable."
            }
        }
    }
}
