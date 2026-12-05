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
    @State private var isEditingEndpoints = true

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

    private var showsEndpointEditor: Bool {
        model.state.routePlan == nil || isEditingEndpoints
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Label("Drive Route", systemImage: "car.fill")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                if model.state.routePlan != nil, !isEditingEndpoints {
                    compactTextButton(title: "Edit", systemImage: "pencil") {
                        isEditingEndpoints = true
                    }
                } else {
                    Button { useCurrentLocationAsOrigin() } label: {
                        Label(isResolvingCurrentLocation ? "Locating…" : "Current as A", systemImage: "location.fill")
                            .font(.caption.weight(.medium))
                            .lineLimit(1)
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.mini)
                    .disabled(isResolvingCurrentLocation)
                    .accessibilityLabel("Use Current Location as A")
                    .accessibilityIdentifier("use-current-origin")

                    compactTextButton(title: "Swap", systemImage: "arrow.up.arrow.down") {
                        swapEndpoints()
                    }
                    .disabled(originLatitude.isEmpty && destinationLatitude.isEmpty)
                }
            }

            if showsEndpointEditor {
                endpointEditor
            }

            if let plan = model.state.routePlan, let result = model.state.drivingResult {
                routeSummary(plan: plan, result: result)
            }
        }
        .animation(LabDesign.snappySpring, value: showsEndpointEditor)
    }

    private var endpointEditor: some View {
        VStack(alignment: .leading, spacing: 8) {
            PlaceSearchField(inputIdentifier: "drive-place-search-input", submitIdentifier: "drive-place-search-submit") { coordinate in
                setEndpoint(coordinate, target: activeTarget)
            }

            if let currentLocationMessage {
                Text(currentLocationMessage)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }

            HStack(spacing: 8) {
                endpointSlot(badge: "A", title: "Origin", color: .green, target: .origin, coordinate: originCoordinate)
                endpointSlot(badge: "B", title: "Destination", color: .red, target: .destination, coordinate: destinationCoordinate)
            }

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
                Task {
                    await model.calculateRoute()
                    if model.state.routePlan != nil {
                        isEditingEndpoints = false
                    }
                }
            }
        }
    }

    private func routeSummary(plan: RoutePlan, result: DrivingResult) -> some View {
        VStack(alignment: .leading, spacing: 7) {
            HStack(spacing: 6) {
                Image(systemName: "checkmark.shield.fill")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.blue)
                Text(model.state.routeDataIsSynthetic ? "Synthetic route preview" : "Apple Maps route")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.blue)
                Spacer(minLength: 4)
                Text(compactMetrics(plan: plan, result: result))
                    .font(.caption2.monospacedDigit())
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }

            ForEach(result.warnings, id: \.self) { warning in
                Text(warning)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }

            LabPrimaryActionButton(
                title: "Start Driving",
                systemImage: "car.fill",
                tint: .blue,
                isLoading: model.state.isStarting,
                isDisabled: !reviewedEndpointsMatch || !model.state.canRequestNewSession,
                identifier: "start-driving"
            ) {
                Task { await model.startDriving() }
            }
        }
        .padding(10)
        .background(Color(.secondarySystemBackground).opacity(0.7), in: RoundedRectangle(cornerRadius: LabDesign.cardCornerRadius, style: .continuous))
    }

    private func compactTextButton(title: String, systemImage: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title, systemImage: systemImage)
                .font(.caption.weight(.medium))
        }
        .buttonStyle(.bordered)
        .controlSize(.mini)
    }

    private func endpointSlot(badge: String, title: String, color: Color, target: DrivePinTarget, coordinate: Coordinate?) -> some View {
        let isTargeted = activeTarget == target
        return Button { activeTarget = target } label: {
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 5) {
                    Text(badge)
                        .font(.caption2.weight(.bold))
                        .foregroundStyle(.white)
                        .frame(width: 16, height: 16)
                        .background(color, in: Circle())
                    Text(title)
                        .font(.caption2.weight(.semibold))
                    Spacer(minLength: 2)
                    if isTargeted {
                        Text("Tap map")
                            .font(.caption2.weight(.medium))
                            .foregroundStyle(color)
                    }
                }
                Text(coordinate.map { String(format: "%.5f, %.5f", $0.latitude, $0.longitude) } ?? "Not set")
                    .font(.caption2.monospacedDigit())
                    .foregroundStyle(coordinate == nil ? .tertiary : .secondary)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 8)
            .padding(.vertical, 6)
            .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(isTargeted ? color.opacity(0.65) : .clear, lineWidth: 1)
            )
        }
        .buttonStyle(.plain)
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
                let coordinate = try await currentLocationService.coordinate(allowSimulated: model.state.session.phase.allowsSimulatedCurrentLocation)
                setEndpoint(coordinate, target: .origin)
            } catch {
                currentLocationMessage = "Current location unavailable; tap the map or search."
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

    private func compactMetrics(plan: RoutePlan, result: DrivingResult) -> String {
        var parts = [formattedLength(plan), formatDuration(result.timeline.durationSeconds)]
        if let estimated = plan.estimatedDurationSeconds {
            parts.append("ETA \(formatDuration(estimated))")
        }
        return parts.joined(separator: " · ")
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
