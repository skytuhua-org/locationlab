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

    private var endpointsAreValid: Bool {
        (try? CoordinateTextParser.parse(latitudeText: originLatitude, longitudeText: originLongitude)) != nil &&
        (try? CoordinateTextParser.parse(latitudeText: destinationLatitude, longitudeText: destinationLongitude)) != nil
    }

    private var reviewedEndpointsMatch: Bool {
        endpointsAreValid &&
        (try? CoordinateTextParser.parse(latitudeText: originLatitude, longitudeText: originLongitude)) == model.state.routeRequest?.origin &&
        (try? CoordinateTextParser.parse(latitudeText: destinationLatitude, longitudeText: destinationLongitude)) == model.state.routeRequest?.destination
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Label("Drive Route", systemImage: "car.fill")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                Button {
                    swapEndpoints()
                } label: {
                    Label("Swap", systemImage: "arrow.up.arrow.down")
                        .font(.caption.weight(.medium))
                }
                .buttonStyle(.bordered)
                .controlSize(.mini)
                .disabled(originLatitude.isEmpty && destinationLatitude.isEmpty)
            }

            endpointSection(
                badge: "A",
                title: "Origin",
                color: .green,
                target: .origin,
                latitude: $originLatitude,
                longitude: $originLongitude,
                latitudeID: "origin-latitude-input",
                longitudeID: "origin-longitude-input"
            )

            endpointSection(
                badge: "B",
                title: "Destination",
                color: .red,
                target: .destination,
                latitude: $destinationLatitude,
                longitude: $destinationLongitude,
                latitudeID: "destination-latitude-input",
                longitudeID: "destination-longitude-input"
            )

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
                        Label("Synthetic route preview", systemImage: "checkmark.shield.fill")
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

                    if !model.state.routeDataIsSynthetic {
                        Text("Provider route display is disabled until display permission is reviewed.")
                            .font(.caption2)
                            .foregroundStyle(.orange)
                    }

                    if !model.state.routeStartConfirmed {
                        Button {
                            model.confirmDrivingStartAtOrigin()
                        } label: {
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

    private func endpointSection(
        badge: String,
        title: String,
        color: Color,
        target: DrivePinTarget,
        latitude: Binding<String>,
        longitude: Binding<String>,
        latitudeID: String,
        longitudeID: String
    ) -> some View {
        let isTargeted = activeTarget == target
        return VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                Text(badge)
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(.white)
                    .frame(width: 18, height: 18)
                    .background(color, in: Circle())
                Text(title)
                    .font(.caption.weight(.semibold))
                Spacer()
                Button {
                    activeTarget = target
                } label: {
                    Text(isTargeted ? "Tap map to set" : "Pick on map")
                        .font(.caption2.weight(.medium))
                        .foregroundStyle(isTargeted ? color : .secondary)
                }
                .buttonStyle(.plain)
            }
            LabCoordinateInputRow(
                latitude: latitude,
                longitude: longitude,
                latitudeID: latitudeID,
                longitudeID: longitudeID
            )
        }
    }

    private func swapEndpoints() {
        let oldOriginLat = originLatitude
        let oldOriginLon = originLongitude
        originLatitude = destinationLatitude
        originLongitude = destinationLongitude
        destinationLatitude = oldOriginLat
        destinationLongitude = oldOriginLon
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
        if total >= 1000 {
            return String(format: "%.2f km", total / 1000)
        }
        return String(format: "%.0f m", total)
    }

    private func formatDuration(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds >= 0, seconds.rounded() < Double(Int.max) else { return "Unavailable" }
        let totalSeconds = Int(seconds.rounded())
        return "\(totalSeconds / 60)m \(totalSeconds % 60)s"
    }
}
