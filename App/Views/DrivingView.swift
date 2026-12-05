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
    var onRequestRecenter: () -> Void = {}

    @State private var currentLocationService = CurrentLocationService()
    @State private var isResolvingCurrentLocation = false
    @State private var currentLocationMessage: String?
    @State private var isEditingEndpoints = true
    @State private var speedMultiplier: Double = 1.0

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
            HStack(alignment: .top, spacing: 6) {
                PlaceSearchField(
                    placeholder: activeTarget == .origin ? "Search origin (A)" : "Search destination (B)",
                    inputIdentifier: "drive-place-search-input",
                    submitIdentifier: "drive-place-search-submit"
                ) { coordinate in
                    setEndpoint(coordinate, target: activeTarget, recenter: true)
                }

                Button {
                    useCurrentLocationAsOrigin()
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
                    .foregroundStyle(.green)
                    .frame(width: 40, height: 40)
                    .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: LabDesign.controlCornerRadius, style: .continuous))
                }
                .buttonStyle(.plain)
                .disabled(isResolvingCurrentLocation)
                .accessibilityLabel("Use Current Location as A")
                .accessibilityIdentifier("use-current-origin")
            }

            if let currentLocationMessage {
                Text(currentLocationMessage)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            ViewThatFits(in: .horizontal) {
                HStack(spacing: 6) {
                    endpointSlot(badge: "A", color: .green, target: .origin, coordinate: originCoordinate)
                    swapButton
                    endpointSlot(badge: "B", color: .red, target: .destination, coordinate: destinationCoordinate)
                }

                VStack(spacing: 6) {
                    endpointSlot(badge: "A", color: .green, target: .origin, coordinate: originCoordinate)
                    endpointSlot(badge: "B", color: .red, target: .destination, coordinate: destinationCoordinate)
                }
            }

            LabPrimaryActionButton(
                title: "Calculate Route",
                systemImage: "point.topleft.down.curvedto.point.bottomright.up",
                tint: .blue,
                isLoading: model.state.isCalculatingRoute,
                isDisabled: !endpointsAreValid || model.state.isCalculatingRoute,
                identifier: "calculate-route"
            ) {
                LabDesign.dismissKeyboard()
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

    private var swapButton: some View {
        Button {
            swapEndpoints()
        } label: {
            Image(systemName: "arrow.left.arrow.right")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)
                .frame(width: 30, height: 34)
                .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        }
        .buttonStyle(.plain)
        .disabled(originLatitude.isEmpty && destinationLatitude.isEmpty)
        .accessibilityLabel("Swap origin and destination")
    }

    private func routeSummary(plan: RoutePlan, result: DrivingResult) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Label(compactMetrics(plan: plan, result: result), systemImage: "car.fill")
                    .font(.subheadline.weight(.medium).monospacedDigit())
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                    .accessibilityIdentifier("route-summary-metrics")
                Spacer(minLength: 4)
                if !isEditingEndpoints {
                    Button("Edit") {
                        isEditingEndpoints = true
                    }
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.blue)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(Color.blue.opacity(0.12), in: Capsule())
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("edit-route-endpoints")
                }
            }

            LabSpeedControl(
                rate: $speedMultiplier,
                baseDurationSeconds: result.timeline.durationSeconds,
                tint: .blue,
                identifierPrefix: "drive"
            )

            LabPrimaryActionButton(
                title: "Start Driving",
                systemImage: "play.fill",
                tint: .blue,
                isLoading: model.state.isStarting,
                isDisabled: !reviewedEndpointsMatch || !model.state.canRequestNewSession,
                identifier: "start-driving"
            ) {
                Task { await model.startDriving(speedMultiplier: speedMultiplier) }
            }
        }
    }

    private func endpointSlot(badge: String, color: Color, target: DrivePinTarget, coordinate: Coordinate?) -> some View {
        let isTargeted = activeTarget == target
        return Button { activeTarget = target } label: {
            HStack(spacing: 6) {
                Text(badge)
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(.white)
                    .lineLimit(1)
                    .minimumScaleFactor(0.6)
                    .frame(width: 24, height: 24)
                    .background(color, in: Circle())
                Text(coordinate.map { String(format: "%.4f, %.4f", $0.latitude, $0.longitude) } ?? "Tap map")
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(coordinate == nil ? (isTargeted ? color : .secondary) : .primary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)
                    .truncationMode(.middle)
                Spacer(minLength: 0)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 8)
            .padding(.vertical, 8)
            .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(isTargeted ? color.opacity(0.75) : .clear, lineWidth: 1.5)
            )
        }
        .buttonStyle(.plain)
    }

    private func setEndpoint(_ coordinate: Coordinate, target: DrivePinTarget, recenter: Bool) {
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
        if recenter {
            onRequestRecenter()
        }
    }

    private func useCurrentLocationAsOrigin() {
        isResolvingCurrentLocation = true
        currentLocationMessage = nil
        Task {
            defer { isResolvingCurrentLocation = false }
            do {
                let coordinate = try await currentLocationService.coordinate(
                    allowSimulated: model.state.session.phase.allowsSimulatedCurrentLocation
                )
                setEndpoint(coordinate, target: .origin, recenter: true)
            } catch {
                currentLocationMessage = "Current location unavailable."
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
        "\(formattedLength(plan)) · \(formatDuration(result.timeline.durationSeconds))"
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
        guard seconds.isFinite, seconds >= 0, seconds.rounded() < Double(Int.max) else { return "--" }
        let totalSeconds = Int(seconds.rounded())
        return "\(totalSeconds / 60)m \(totalSeconds % 60)s"
    }
}
