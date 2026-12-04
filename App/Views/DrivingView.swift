import SwiftUI
import LocationContracts
import AppModel

struct DrivingView: View {
    let model: LocationLabModel

    @Binding var originLatitude: String
    @Binding var originLongitude: String
    @Binding var destinationLatitude: String
    @Binding var destinationLongitude: String
    @Binding var activeTarget: DrivePinTarget

    @State private var currentLocationService = CurrentLocationService()
    @State private var isResolvingCurrentLocation = false
    @State private var currentLocationMessage: String?

    private var endpointsAreValid: Bool {
        originCoordinate != nil && destinationCoordinate != nil
    }

    private var originCoordinate: Coordinate? {
        try? CoordinateTextParser.parse(latitudeText: originLatitude, longitudeText: originLongitude)
    }

    private var destinationCoordinate: Coordinate? {
        try? CoordinateTextParser.parse(latitudeText: destinationLatitude, longitudeText: destinationLongitude)
    }

    private var reviewedEndpointsMatch: Bool {
        endpointsAreValid &&
        originCoordinate == model.state.routeRequest?.origin &&
        destinationCoordinate == model.state.routeRequest?.destination
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Label("Drive Route", systemImage: "car.fill")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                Button { swapEndpoints() } label: {
                    Label("Swap", systemImage: "arrow.up.arrow.down")
                        .font(.caption.weight(.medium))
                }
                .buttonStyle(.bordered)
                .controlSize(.mini)
                .disabled(originLatitude.isEmpty && destinationLatitude.isEmpty)
            }

            PlaceSearchField(inputIdentifier: "drive-place-search-input", submitIdentifier: "drive-place-search-submit") { coordinate in
                setEndpoint(coordinate, target: activeTarget)
            }

            Button { useCurrentLocationAsOrigin() } label: {
                Label(isResolvingCurrentLocation ? "Finding current location…" : "Start from Current Location", systemImage: "location.fill")
                    .font(.subheadline.weight(.semibold))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 7)
            }
            .buttonStyle(.bordered)
            .buttonBorderShape(.roundedRectangle(radius: 12))
            .disabled(isResolvingCurrentLocation)
            .accessibilityIdentifier("use-current-origin")

            if let currentLocationMessage {
                Text(currentLocationMessage)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            endpointSection(badge: "A", title: "Origin", color: .green, target: .origin, coordinate: originCoordinate)
            endpointSection(badge: "B", title: "Destination", color: .red, target: .destination, coordinate: destinationCoordinate)

            LabPrimaryActionButton(
                title: "Calculate Route",
                systemImage: "point.topleft.down.curvedto.point.bottomright.up",
                tint: .blue,
                isLoading: model.state.isCalculatingRoute,
                isDisabled: !endpointsAreValid || model.state.isCalculatingRoute,
                identifier: "calculate-route"
            ) {
                try? model.setRouteEndpoints(
                    originLatitudeText: originLatitude,
                    originLongitudeText: originLongitude,
                    destinationLatitudeText: destinationLatitude,
                    destinationLongitudeText: destinationLongitude
                )
                Task { await model.calculateRoute() }
            }

            if let plan = model.state.routePlan, let result = model.state.drivingResult {
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Label(model.state.routeDataIsSynthetic ? "Synthetic route preview" : "Apple Maps route", systemImage: "checkmark.shield.fill")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.blue)
                        Spacer()
                        Text(plan.retrievedAt.formatted(date: .omitted, time: .shortened))
                            .font(.caption2.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }

                    HStack(spacing: 8) {
                        LabMetricTile(label: "Distance", value: formattedLength(plan))
                        LabMetricTile(label: "Modeled", value: formatDuration(result.timeline.durationSeconds))
                        if let estimated = plan.estimatedDurationSeconds {
                            LabMetricTile(label: "Est. ETA", value: formatDuration(estimated))
                        }
                    }

                    Text(plan.policy.attribution)
                        .font(.caption2)
                        .foregroundStyle(.secondary)

                    ForEach(result.warnings, id: \.self) { warning in
                        Text(warning)
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }

                    if !model.state.routeStartConfirmed {
                        Button { model.confirmDrivingStartAtOrigin() } label: {
                            Label("Confirm Start at Origin A", systemImage: "checkmark.circle")
                                .font(.subheadline.weight(.semibold))
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 6)
                        }
                        .buttonStyle(.bordered)
                        .buttonBorderShape(.roundedRectangle(radius: 12))
                        .tint(.green)
                        .accessibilityIdentifier("confirm-route-origin")
                    }

                    LabPrimaryActionButton(
                        title: "Start Driving at 1x",
                        systemImage: "car.fill",
                        tint: .blue,
                        isLoading: model.state.isStarting,
                        isDisabled: !reviewedEndpointsMatch || !model.state.routeStartConfirmed || !model.state.canRequestNewSession,
                        identifier: "start-driving"
                    ) {
                        Task { await model.startDriving() }
                    }
                }
                .padding(12)
                .background(Color(.secondarySystemBackground).opacity(0.7), in: RoundedRectangle(cornerRadius: LabDesign.cardCornerRadius, style: .continuous))
            }
        }
    }

    private func endpointSection(badge: String, title: String, color: Color, target: DrivePinTarget, coordinate: Coordinate?) -> some View {
        let isTargeted = activeTarget == target
        return VStack(alignment: .leading, spacing: 5) {
            HStack(spacing: 6) {
                Text(badge)
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(.white)
                    .frame(width: 18, height: 18)
                    .background(color, in: Circle())
                Text(title)
                    .font(.caption.weight(.semibold))
                Spacer()
                Button { activeTarget = target } label: {
                    Text(isTargeted ? "Tap map to set" : "Pick on map")
                        .font(.caption2.weight(.medium))
                        .foregroundStyle(isTargeted ? color : .secondary)
                }
                .buttonStyle(.plain)
            }
            if let coordinate {
                Text(String(format: "%.5f, %.5f", coordinate.latitude, coordinate.longitude))
                    .font(.caption2.monospacedDigit())
                    .foregroundStyle(.secondary)
            } else {
                Text("No \(title.lowercased()) selected")
                    .font(.caption2)
                    .foregroundStyle(.tertiary)
            }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 7)
        .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
    }

    private func setEndpoint(_ coordinate: Coordinate, target: DrivePinTarget) {
        let lat = String(format: "%.6f", coordinate.latitude)
        let lon = String(format: "%.6f", coordinate.longitude)
        if target == .origin {
            originLatitude = lat
            originLongitude = lon
            activeTarget = .destination
        } else {
            destinationLatitude = lat
            destinationLongitude = lon
        }
        commitEndpoints()
    }

    private func useCurrentLocationAsOrigin() {
        isResolvingCurrentLocation = true
        currentLocationMessage = nil
        Task {
            defer { isResolvingCurrentLocation = false }
            do {
                let coordinate = try await currentLocationService.coordinate()
                setEndpoint(coordinate, target: .origin)
                currentLocationMessage = "Using your current location as the route origin."
            } catch {
                currentLocationMessage = "Current location is unavailable. You can tap the map or search instead."
            }
        }
    }

    private func swapEndpoints() {
        let oldOriginLat = originLatitude
        let oldOriginLon = originLongitude
        originLatitude = destinationLatitude
        originLongitude = destinationLongitude
        destinationLatitude = oldOriginLat
        destinationLongitude = oldOriginLon
        commitEndpoints()
    }

    private func commitEndpoints() {
        try? model.setRouteEndpoints(
            originLatitudeText: originLatitude,
            originLongitudeText: originLongitude,
            destinationLatitudeText: destinationLatitude,
            destinationLongitudeText: destinationLongitude
        )
    }

    private func formattedLength(_ plan: RoutePlan) -> String {
        guard let first = plan.vertices.first else { return "0 m" }
        var total = 0.0
        var prior = first
        for coordinate in plan.vertices.dropFirst() {
            total += prior.distance(to: coordinate)
            prior = coordinate
        }
        return total >= 1000 ? String(format: "%.2f km", total / 1000) : String(format: "%.0f m", total)
    }

    private func formatDuration(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds >= 0, seconds.rounded() < Double(Int.max) else { return "Unavailable" }
        let totalSeconds = Int(seconds.rounded())
        return "\(totalSeconds / 60)m \(totalSeconds % 60)s"
    }
}
