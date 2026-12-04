import SwiftUI
import LocationContracts
import AppModel

struct DrivingView: View {
    let model: LocationLabModel

    @State private var originLatitude = ""
    @State private var originLongitude = ""
    @State private var destinationLatitude = ""
    @State private var destinationLongitude = ""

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
        VStack(alignment: .leading, spacing: 16) {
            Text("Review a synthetic preview route before starting. No road or traffic provider is live in this build.")
                .font(.footnote)
                .foregroundStyle(.secondary)

            MapScreen(
                selectedCoordinate: try? CoordinateTextParser.parse(latitudeText: originLatitude, longitudeText: originLongitude),
                secondaryCoordinate: try? CoordinateTextParser.parse(latitudeText: destinationLatitude, longitudeText: destinationLongitude),
                routeCoordinates: model.state.routeDataIsSynthetic ? (model.state.routePlan?.vertices ?? []) : [],
                gpxCoordinates: []
            ) { coordinate in
                if (try? CoordinateTextParser.parse(latitudeText: originLatitude, longitudeText: originLongitude)) == nil {
                    originLatitude = String(format: "%.7f", coordinate.latitude)
                    originLongitude = String(format: "%.7f", coordinate.longitude)
                } else {
                    destinationLatitude = String(format: "%.7f", coordinate.latitude)
                    destinationLongitude = String(format: "%.7f", coordinate.longitude)
                }
                try? model.setRouteEndpoints(
                    originLatitudeText: originLatitude,
                    originLongitudeText: originLongitude,
                    destinationLatitudeText: destinationLatitude,
                    destinationLongitudeText: destinationLongitude
                )
            }

            coordinateEntry(title: "Origin", latitude: $originLatitude, longitude: $originLongitude, latitudeID: "origin-latitude-input", longitudeID: "origin-longitude-input")
            coordinateEntry(title: "Destination", latitude: $destinationLatitude, longitude: $destinationLongitude, latitudeID: "destination-latitude-input", longitudeID: "destination-longitude-input")

            Button {
                try? model.setRouteEndpoints(
                    originLatitudeText: originLatitude,
                    originLongitudeText: originLongitude,
                    destinationLatitudeText: destinationLatitude,
                    destinationLongitudeText: destinationLongitude
                )
                Task { await model.calculateRoute() }
            } label: {
                Label("Calculate Route", systemImage: "point.topleft.down.curvedto.point.bottomright.up")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .disabled(!endpointsAreValid || model.state.isCalculatingRoute)
            .accessibilityIdentifier("calculate-route")

            if let plan = model.state.routePlan, let result = model.state.drivingResult {
                VStack(alignment: .leading, spacing: 8) {
                    Label("Synthetic route preview", systemImage: "checkmark.shield")
                        .font(.headline)
                    Text("Length: \(formattedLength(plan))")
                    if let estimated = plan.estimatedDurationSeconds {
                        Text("Provider estimated ETA: \(formatDuration(estimated))")
                    }
                    Text("Modeled duration: \(formatDuration(result.timeline.durationSeconds))")
                    Text("Retrieved: \(plan.retrievedAt.formatted(date: .abbreviated, time: .standard))")
                    Text("Attribution: \(plan.policy.attribution)")
                        .font(.footnote)
                    ForEach(result.warnings, id: \.self) { warning in
                        Text(warning)
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                    if !model.state.routeDataIsSynthetic {
                        Text("Provider route display is disabled until display permission is reviewed.")
                            .font(.footnote)
                            .foregroundStyle(.orange)
                    }
                }
                .padding()
                .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 12))

                if !model.state.routeStartConfirmed {
                    Button("Confirm Start at Origin A") { model.confirmDrivingStartAtOrigin() }
                        .buttonStyle(.bordered)
                        .accessibilityIdentifier("confirm-route-origin")
                }

                Button {
                    Task { await model.startDriving() }
                } label: {
                    Label("Start Driving at 1x", systemImage: "car.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .disabled(!reviewedEndpointsMatch || !model.state.routeStartConfirmed || !model.state.canRequestNewSession)
                .accessibilityIdentifier("start-driving")
            }
        }
    }

    private func coordinateEntry(title: String, latitude: Binding<String>, longitude: Binding<String>, latitudeID: String, longitudeID: String) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title)
                .font(.headline)
            HStack {
                TextField("Latitude", text: latitude)
                    .keyboardType(.numbersAndPunctuation)
                    .textFieldStyle(.roundedBorder)
                    .accessibilityIdentifier(latitudeID)
                TextField("Longitude", text: longitude)
                    .keyboardType(.numbersAndPunctuation)
                    .textFieldStyle(.roundedBorder)
                    .accessibilityIdentifier(longitudeID)
            }
        }
    }

    private func formattedLength(_ plan: RoutePlan) -> String {
        guard let first = plan.vertices.first else { return "0 m" }
        var total = 0.0
        var prior = first
        for coordinate in plan.vertices.dropFirst() {
            total += prior.distance(to: coordinate)
            prior = coordinate
        }
        return String(format: "%.0f m", total)
    }

    private func formatDuration(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds >= 0, seconds.rounded() < Double(Int.max) else { return "Unavailable" }
        let totalSeconds = Int(seconds.rounded())
        return "\(totalSeconds / 60) min \(totalSeconds % 60) s"
    }
}
