import SwiftUI
import MapKit
import LocationContracts
import AppModel

enum MapDisplayLimits {
    static let maximumRenderedGPXSegments = 200
    static let maximumRenderedGPXPoints = 2_000
}

enum LabMapStyleOption: String, CaseIterable {
    case standard
    case hybrid

    var mapStyle: MapStyle {
        switch self {
        case .standard:
            return .standard(elevation: .realistic)
        case .hybrid:
            return .hybrid(elevation: .realistic)
        }
    }

    var next: LabMapStyleOption {
        switch self {
        case .standard: return .hybrid
        case .hybrid: return .standard
        }
    }

    var systemImage: String {
        switch self {
        case .standard: return "map"
        case .hybrid: return "globe.americas.fill"
        }
    }

    var accessibilityLabel: String {
        switch self {
        case .standard: return "Switch to satellite map"
        case .hybrid: return "Switch to standard map"
        }
    }
}

struct MapScreen: View {
    let mode: AppMode
    let selectedCoordinate: Coordinate?
    let secondaryCoordinate: Coordinate?
    let plannedCoordinate: Coordinate?
    let routeCoordinates: [Coordinate]
    let gpxSegments: [[Coordinate]]
    let allowsSelection: Bool
    let accessibilityID: String
    let mapStyleOption: LabMapStyleOption
    let recenterToken: Int
    let onSelect: (Coordinate) -> Void

    init(
        mode: AppMode = .hold,
        selectedCoordinate: Coordinate?,
        secondaryCoordinate: Coordinate?,
        plannedCoordinate: Coordinate? = nil,
        routeCoordinates: [Coordinate],
        gpxSegments: [[Coordinate]],
        allowsSelection: Bool = true,
        accessibilityID: String = "preview-map",
        mapStyleOption: LabMapStyleOption = .standard,
        recenterToken: Int = 0,
        onSelect: @escaping (Coordinate) -> Void
    ) {
        self.mode = mode
        self.selectedCoordinate = selectedCoordinate
        self.secondaryCoordinate = secondaryCoordinate
        self.plannedCoordinate = plannedCoordinate
        self.routeCoordinates = routeCoordinates
        self.gpxSegments = gpxSegments
        self.allowsSelection = allowsSelection
        self.accessibilityID = accessibilityID
        self.mapStyleOption = mapStyleOption
        self.recenterToken = recenterToken
        self.onSelect = onSelect
    }

    @State private var cameraPosition: MapCameraPosition = .region(
        MKCoordinateRegion(
            center: CLLocationCoordinate2D(latitude: 37.7749, longitude: -122.4194),
            span: MKCoordinateSpan(latitudeDelta: 0.12, longitudeDelta: 0.12)
        )
    )

    private var displayedGPXSegments: [[Coordinate]] {
        let segments = Array(gpxSegments.filter { !$0.isEmpty }.prefix(MapDisplayLimits.maximumRenderedGPXSegments))
        guard !segments.isEmpty else { return [] }
        let perSegmentLimit = max(1, MapDisplayLimits.maximumRenderedGPXPoints / segments.count)
        return segments.map { thinned($0, limit: perSegmentLimit) }
    }

    private var framingSignature: String {
        let sel = selectedCoordinate.map { "\($0.latitude),\($0.longitude)" } ?? "nil"
        let sec = secondaryCoordinate.map { "\($0.latitude),\($0.longitude)" } ?? "nil"
        let routeCount = routeCoordinates.count
        let gpxCount = gpxSegments.reduce(0) { $0 + $1.count }
        return "\(mode.rawValue)|\(sel)|\(sec)|\(routeCount)|\(gpxCount)|\(recenterToken)"
    }

    var body: some View {
        MapReader { proxy in
            Map(position: $cameraPosition) {
                UserAnnotation()
                if let selectedCoordinate {
                    Annotation(
                        mode == .drive ? "Origin A" : "Hold Pin",
                        coordinate: selectedCoordinate.mapCoordinate,
                        anchor: .bottom
                    ) {
                        pinBadge(
                            symbol: mode == .drive ? "a.circle.fill" : "mappin.circle.fill",
                            color: mode == .drive ? .green : .blue
                        )
                    }
                }
                if let secondaryCoordinate {
                    Annotation(
                        "Destination B",
                        coordinate: secondaryCoordinate.mapCoordinate,
                        anchor: .bottom
                    ) {
                        pinBadge(symbol: "b.circle.fill", color: .red)
                    }
                }
                if let plannedCoordinate {
                    Annotation("Planned Position", coordinate: plannedCoordinate.mapCoordinate) {
                        ZStack {
                            Circle()
                                .fill(.blue.opacity(0.22))
                                .frame(width: 30, height: 30)
                            Circle()
                                .fill(.white)
                                .frame(width: 16, height: 16)
                                .shadow(color: .black.opacity(0.25), radius: 3, y: 1)
                            Circle()
                                .fill(.blue)
                                .frame(width: 11, height: 11)
                        }
                    }
                }
                if routeCoordinates.count > 1 {
                    MapPolyline(coordinates: routeCoordinates.map(\.mapCoordinate))
                        .stroke(.blue, style: StrokeStyle(lineWidth: 5, lineCap: .round, lineJoin: .round))
                }
                ForEach(Array(displayedGPXSegments.enumerated()), id: \.offset) { _, segment in
                    if segment.count > 1 {
                        MapPolyline(coordinates: segment.map(\.mapCoordinate))
                            .stroke(.orange, style: StrokeStyle(lineWidth: 4.5, lineCap: .round, lineJoin: .round))
                    } else if let point = segment.first {
                        Marker("GPX point", coordinate: point.mapCoordinate)
                            .tint(.orange)
                    }
                }
            }
            .mapStyle(mapStyleOption.mapStyle)
            .mapControls {
                MapCompass()
                    .mapControlVisibility(.hidden)
            }
            .onTapGesture { point in
                guard allowsSelection,
                      let location = proxy.convert(point, from: .local),
                      let coordinate = try? Coordinate(latitude: location.latitude, longitude: location.longitude) else { return }
                onSelect(coordinate)
            }
        }
        .onChange(of: framingSignature) { _, _ in
            updateCamera()
        }
        .onAppear {
            updateCamera()
        }
        .accessibilityLabel(allowsSelection
            ? "Preview map. Pins are user-selected or synthetic, not the phone's actual location."
            : "GPX track review map. Orange lines are local imported data, not the phone's actual location.")
        .accessibilityIdentifier(accessibilityID)
    }

    private func pinBadge(symbol: String, color: Color) -> some View {
        ZStack {
            Circle()
                .fill(.white)
                .frame(width: 30, height: 30)
                .shadow(color: .black.opacity(0.25), radius: 4, x: 0, y: 2)
            Image(systemName: symbol)
                .font(.system(size: 26, weight: .semibold))
                .foregroundStyle(color)
        }
    }

    private func updateCamera() {
        var points: [Coordinate] = []
        if let selectedCoordinate { points.append(selectedCoordinate) }
        if let secondaryCoordinate { points.append(secondaryCoordinate) }
        if !routeCoordinates.isEmpty {
            points.append(contentsOf: routeCoordinates)
        }
        if !displayedGPXSegments.isEmpty {
            for segment in displayedGPXSegments {
                points.append(contentsOf: segment)
            }
        }
        guard !points.isEmpty else { return }

        if points.count == 1, let only = points.first {
            // Offset slightly southward so the pin sits cleanly above the bottom control sheet.
            let center = CLLocationCoordinate2D(latitude: only.latitude - 0.0025, longitude: only.longitude)
            let region = MKCoordinateRegion(
                center: center,
                span: MKCoordinateSpan(latitudeDelta: 0.02, longitudeDelta: 0.02)
            )
            withAnimation(LabDesign.spring) {
                cameraPosition = .region(region)
            }
            return
        }

        let lats = points.map(\.latitude)
        let lons = points.map(\.longitude)
        guard let minLat = lats.min(), let maxLat = lats.max(),
              let minLon = lons.min(), let maxLon = lons.max() else { return }

        let latDelta = max((maxLat - minLat) * 2.1, 0.008)
        let lonDelta = max((maxLon - minLon) * 1.6, 0.008)
        let centerLat = (minLat + maxLat) / 2 - latDelta * 0.14
        let centerLon = (minLon + maxLon) / 2

        let region = MKCoordinateRegion(
            center: CLLocationCoordinate2D(latitude: centerLat, longitude: centerLon),
            span: MKCoordinateSpan(latitudeDelta: min(latDelta, 140), longitudeDelta: min(lonDelta, 300))
        )
        withAnimation(LabDesign.spring) {
            cameraPosition = .region(region)
        }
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
