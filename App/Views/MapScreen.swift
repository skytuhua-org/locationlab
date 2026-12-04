import SwiftUI
import MapKit
import LocationContracts

struct MapScreen: View {
    let selectedCoordinate: Coordinate?
    let secondaryCoordinate: Coordinate?
    let routeCoordinates: [Coordinate]
    let gpxCoordinates: [Coordinate]
    let onSelect: (Coordinate) -> Void

    @State private var cameraPosition: MapCameraPosition = .automatic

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
                if gpxCoordinates.count > 1 {
                    MapPolyline(coordinates: gpxCoordinates.map(\.mapCoordinate))
                        .stroke(.green, lineWidth: 3)
                }
            }
            .onTapGesture { point in
                guard let location = proxy.convert(point, from: .local),
                      let coordinate = try? Coordinate(latitude: location.latitude, longitude: location.longitude) else { return }
                onSelect(coordinate)
            }
        }
        .frame(minHeight: 240)
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .accessibilityLabel("Preview map. Pins are user-selected or synthetic, not the phone's actual location.")
    }
}

private extension Coordinate {
    var mapCoordinate: CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
    }
}
