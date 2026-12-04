import SwiftUI
import MapKit
import LocationContracts

enum MapDisplayLimits {
    static let maximumRenderedGPXSegments = 200
    static let maximumRenderedGPXPoints = 2_000
}

struct MapScreen: View {
    let selectedCoordinate: Coordinate?
    let secondaryCoordinate: Coordinate?
    let routeCoordinates: [Coordinate]
    let gpxSegments: [[Coordinate]]
    let allowsSelection: Bool
    let accessibilityID: String
    let onSelect: (Coordinate) -> Void

    init(
        selectedCoordinate: Coordinate?,
        secondaryCoordinate: Coordinate?,
        routeCoordinates: [Coordinate],
        gpxSegments: [[Coordinate]],
        allowsSelection: Bool = true,
        accessibilityID: String = "preview-map",
        onSelect: @escaping (Coordinate) -> Void
    ) {
        self.selectedCoordinate = selectedCoordinate
        self.secondaryCoordinate = secondaryCoordinate
        self.routeCoordinates = routeCoordinates
        self.gpxSegments = gpxSegments
        self.allowsSelection = allowsSelection
        self.accessibilityID = accessibilityID
        self.onSelect = onSelect
    }

    @State private var cameraPosition: MapCameraPosition = .automatic

    private var displayedGPXSegments: [[Coordinate]] {
        let segments = Array(gpxSegments.filter { !$0.isEmpty }.prefix(MapDisplayLimits.maximumRenderedGPXSegments))
        guard !segments.isEmpty else { return [] }
        let perSegmentLimit = max(1, MapDisplayLimits.maximumRenderedGPXPoints / segments.count)
        return segments.map { thinned($0, limit: perSegmentLimit) }
    }

    var body: some View {
        MapReader { proxy in
            Map(position: $cameraPosition) {
                if let selectedCoordinate {
                    Marker("Selected coordinate", coordinate: selectedCoordinate.mapCoordinate)
                }
                if let secondaryCoordinate {
                    Marker("Destination", coordinate: secondaryCoordinate.mapCoordinate)
                }
                if routeCoordinates.count > 1 {
                    MapPolyline(coordinates: routeCoordinates.map(\.mapCoordinate))
                        .stroke(.blue, lineWidth: 4)
                }
                ForEach(Array(displayedGPXSegments.enumerated()), id: \.offset) { _, segment in
                    if segment.count > 1 {
                        MapPolyline(coordinates: segment.map(\.mapCoordinate))
                            .stroke(.orange, lineWidth: 4)
                    } else if let point = segment.first {
                        Marker("GPX point", coordinate: point.mapCoordinate)
                            .tint(.orange)
                    }
                }
            }
            .onTapGesture { point in
                guard allowsSelection,
                      let location = proxy.convert(point, from: .local),
                      let coordinate = try? Coordinate(latitude: location.latitude, longitude: location.longitude) else { return }
                onSelect(coordinate)
            }
        }
        .frame(minHeight: 240)
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .accessibilityLabel(allowsSelection
            ? "Preview map. Pins are user-selected or synthetic, not the phone's actual location."
            : "GPX track review map. Orange lines are local imported data, not the phone's actual location.")
        .accessibilityIdentifier(accessibilityID)
    }

    private func thinned(_ coordinates: [Coordinate], limit: Int) -> [Coordinate] {
        guard coordinates.count > limit, limit > 0 else { return coordinates }
        if limit == 1 { return [coordinates[0]] }
        return (0..<limit).map { index in
            let fraction = Double(index) / Double(limit - 1)
            let sourceIndex = min(coordinates.count - 1, Int((fraction * Double(coordinates.count - 1)).rounded()))
            return coordinates[sourceIndex]
        }
    }
}

private extension Coordinate {
    var mapCoordinate: CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
    }
}
