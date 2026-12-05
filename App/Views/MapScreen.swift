import SwiftUI
import MapKit
import LocationContracts
import AppModel

enum MapDisplayLimits {
    static let maximumRenderedGPXSegments = 200
    static let maximumRenderedGPXPoints = 2_000
}

private enum MapSegmentStyle: Sendable {
    case auxiliary
    case gpx
}

private struct MapSegmentContent: MapContent {
    let segment: [Coordinate]
    let style: MapSegmentStyle

    nonisolated init(segment: [Coordinate], style: MapSegmentStyle) {
        self.segment = segment
        self.style = style
    }

    @MapContentBuilder
    var body: some MapContent {
        if segment.count > 1 {
            switch style {
            case .auxiliary:
                MapPolyline(coordinates: segment.map(\.mapCoordinate))
                    .stroke(.blue.opacity(0.85), style: StrokeStyle(lineWidth: 4, lineCap: .round, lineJoin: .round, dash: [8, 6]))
            case .gpx:
                MapPolyline(coordinates: segment.map(\.mapCoordinate))
                    .stroke(.orange, style: StrokeStyle(lineWidth: 4.5, lineCap: .round, lineJoin: .round))
            }
        } else if style == .gpx, let point = segment.first {
            Marker("GPX", coordinate: point.mapCoordinate)
                .tint(.orange)
        }
    }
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
    let auxiliaryRoutes: [[Coordinate]]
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
        auxiliaryRoutes: [[Coordinate]] = [],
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
        self.auxiliaryRoutes = auxiliaryRoutes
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

    /// Only reframe camera on explicit user-requested actions (recenter, search, current location,
    /// route calculation, or GPX track load) — never hijack the camera on direct map taps.
    private var autoFrameSignature: String {
        let routeCount = routeCoordinates.count
        let routeStart = routeCoordinates.first.map { "\($0.latitude),\($0.longitude)" } ?? ""
        let gpxCount = gpxSegments.reduce(0) { $0 + $1.count }
        let gpxStart = gpxSegments.first?.first.map { "\($0.latitude),\($0.longitude)" } ?? ""
        return "\(routeCount)|\(routeStart)|\(gpxCount)|\(gpxStart)|\(recenterToken)"
    }

    var body: some View {
        MapReader { proxy in
            Map(position: $cameraPosition) {
                UserAnnotation()
                if let selectedCoordinate {
                    Annotation(
                        "",
                        coordinate: selectedCoordinate.mapCoordinate,
                        anchor: .bottom
                    ) {
                        pinBadge(
                            label: mode == .drive ? "A" : nil,
                            symbol: mode == .drive ? nil : "mappin",
                            color: mode == .drive ? .green : .blue
                        )
                    }
                    .annotationTitles(.hidden)
                }
                if let secondaryCoordinate {
                    Annotation(
                        "",
                        coordinate: secondaryCoordinate.mapCoordinate,
                        anchor: .bottom
                    ) {
                        pinBadge(label: "B", symbol: nil, color: .red)
                    }
                    .annotationTitles(.hidden)
                }
                if let plannedCoordinate {
                    Annotation("", coordinate: plannedCoordinate.mapCoordinate) {
                        ZStack {
                            Circle()
                                .fill(.blue.opacity(0.22))
                                .frame(width: 28, height: 28)
                            Circle()
                                .fill(.white)
                                .frame(width: 15, height: 15)
                                .shadow(color: .black.opacity(0.25), radius: 3, y: 1)
                            Circle()
                                .fill(.blue)
                                .frame(width: 10, height: 10)
                        }
                    }
                    .annotationTitles(.hidden)
                }
                if routeCoordinates.count > 1 {
                    MapPolyline(coordinates: routeCoordinates.map(\.mapCoordinate))
                        .stroke(.blue, style: StrokeStyle(lineWidth: 5, lineCap: .round, lineJoin: .round))
                }
                ForEach(Array(auxiliaryRoutes.enumerated()), id: \.offset) { @Sendable entry in
                    MapSegmentContent(segment: entry.element, style: .auxiliary)
                }
                ForEach(Array(displayedGPXSegments.enumerated()), id: \.offset) { @Sendable entry in
                    MapSegmentContent(segment: entry.element, style: .gpx)
                }
            }
            .mapStyle(mapStyleOption.mapStyle)
            .mapControls {
                MapCompass()
                    .mapControlVisibility(.hidden)
            }
            .onTapGesture { point in
                LabDesign.dismissKeyboard()
                guard allowsSelection,
                      let location = proxy.convert(point, from: .local),
                      let coordinate = try? Coordinate(latitude: location.latitude, longitude: location.longitude) else { return }
                onSelect(coordinate)
            }
        }
        .onChange(of: autoFrameSignature) { _, _ in
            updateCamera()
        }
        .onAppear {
            updateCamera()
        }
        .accessibilityLabel(allowsSelection ? "Map" : "GPX track map")
        .accessibilityIdentifier(accessibilityID)
    }

    private func pinBadge(label: String?, symbol: String?, color: Color) -> some View {
        VStack(spacing: 0) {
            ZStack {
                Circle()
                    .fill(color)
                    .frame(width: 28, height: 28)
                    .overlay(Circle().strokeBorder(.white, lineWidth: 2))
                    .shadow(color: .black.opacity(0.28), radius: 4, x: 0, y: 2)
                if let label {
                    Text(label)
                        .font(.caption.weight(.bold))
                        .foregroundStyle(.white)
                } else if let symbol {
                    Image(systemName: symbol)
                        .font(.caption.weight(.bold))
                        .foregroundStyle(.white)
                }
            }
            PinPointer()
                .fill(color)
                .frame(width: 10, height: 7)
                .offset(y: -1)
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
            let center = CLLocationCoordinate2D(latitude: only.latitude - 0.0015, longitude: only.longitude)
            let region = MKCoordinateRegion(
                center: center,
                span: MKCoordinateSpan(latitudeDelta: 0.018, longitudeDelta: 0.018)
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

        let latDelta = max((maxLat - minLat) * 1.85, 0.008)
        let lonDelta = max((maxLon - minLon) * 1.5, 0.008)
        let centerLat = (minLat + maxLat) / 2 - latDelta * 0.08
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

private struct PinPointer: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: rect.minX, y: rect.minY))
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.minY))
        path.addLine(to: CGPoint(x: rect.midX, y: rect.maxY))
        path.closeSubpath()
        return path
    }
}

private extension Coordinate {
    var mapCoordinate: CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
    }
}
