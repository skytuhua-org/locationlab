import SwiftUI
import LocationContracts
@preconcurrency import CoreLocation

@MainActor
final class ObserverModel: NSObject, ObservableObject, CLLocationManagerDelegate {
    @Published private(set) var permissionText = "Location permission has not been requested."
    @Published private(set) var updateStatusText: String?
    @Published private(set) var sampleCount = 0
    @Published private(set) var latestSourceText = "No receiver samples."
    @Published private(set) var recording = false

    private let manager = CLLocationManager()
    private let recorder = ObservationRecorder()
    private let clockOrigin = ContinuousClock.now
    private var startRequested = false

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.distanceFilter = kCLDistanceFilterNone
    }

    func startRecording() {
        startRequested = true
        updateStatusText = nil
        switch manager.authorizationStatus {
        case .notDetermined:
            permissionText = "Requesting when-in-use location permission."
            manager.requestWhenInUseAuthorization()
        case .authorizedWhenInUse:
            beginUpdates()
        case .authorizedAlways:
            permissionText = "Always permission is not required; using when-in-use recording only."
            beginUpdates()
        case .denied:
            permissionText = "Location permission was denied. Recording is stopped."
            startRequested = false
        case .restricted:
            permissionText = "Location permission is restricted. Recording is stopped."
            startRequested = false
        @unknown default:
            permissionText = "Location permission is unavailable. Recording is stopped."
            startRequested = false
        }
    }

    func stopRecording() {
        startRequested = false
        recording = false
        updateStatusText = nil
        manager.stopUpdatingLocation()
        Task { await recorder.stop() }
    }

    func clearSamples() {
        Task {
            await recorder.clear()
            await refreshCount()
        }
        latestSourceText = "No receiver samples."
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        Task { @MainActor in
            switch manager.authorizationStatus {
            case .authorizedWhenInUse:
                self.permissionText = "When-in-use permission granted."
                if self.startRequested || self.recording { self.beginUpdates() }
            case .authorizedAlways:
                self.permissionText = "Always permission is present; observer uses foreground updates only."
                if self.startRequested || self.recording { self.beginUpdates() }
            case .denied:
                self.permissionText = "Location permission was denied."
                self.stopRecording()
            case .restricted:
                self.permissionText = "Location permission is restricted."
                self.stopRecording()
            case .notDetermined:
                self.permissionText = "Location permission has not been requested."
            @unknown default:
                self.permissionText = "Location permission is unavailable."
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        let arrival = DispatchTime.now().uptimeNanoseconds
        Task { @MainActor in
            if !locations.isEmpty { self.updateStatusText = nil }
            for location in locations {
                guard let coordinate = try? Coordinate(
                    latitude: location.coordinate.latitude,
                    longitude: location.coordinate.longitude
                ) else { continue }
                let horizontalAccuracy = location.horizontalAccuracy >= 0 ? location.horizontalAccuracy : nil
                let verticalAccuracy = location.verticalAccuracy >= 0 ? location.verticalAccuracy : nil
                let speed = location.speed >= 0 ? location.speed : nil
                let course = location.course >= 0 ? location.course : nil
                let source = location.sourceInformation
                _ = await self.recorder.record(
                    coordinate: coordinate,
                    wallTimestamp: location.timestamp,
                    arrivalNanoseconds: arrival,
                    horizontalAccuracy: horizontalAccuracy,
                    verticalAccuracy: verticalAccuracy,
                    altitude: verticalAccuracy == nil ? nil : location.altitude,
                    speed: speed,
                    course: course,
                    simulatedBySoftware: source?.isSimulatedBySoftware,
                    producedByAccessory: source?.isProducedByAccessory
                )
                self.latestSourceText = "simulated=\(source?.isSimulatedBySoftware.description ?? "unavailable"), accessory=\(source?.isProducedByAccessory.description ?? "unavailable")"
            }
            await self.refreshCount()
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        Task { @MainActor in
            self.updateStatusText = "Location updates failed. Recording state is unchanged."
        }
    }

    private func beginUpdates() {
        guard !recording else { return }
        recording = true
        manager.startUpdatingLocation()
    }

    private func refreshCount() async {
        sampleCount = await recorder.count()
    }
}

struct ObserverView: View {
    @StateObject private var model = ObserverModel()

    var body: some View {
        VStack(spacing: 16) {
            Text("Independent Location Observer")
                .font(.title2)
            Text(model.updateStatusText ?? model.permissionText)
                .multilineTextAlignment(.center)
            Text("Samples: \(model.sampleCount)")
                .accessibilityIdentifier("observer.sampleCount")
            Text(model.latestSourceText)
                .font(.footnote)
                .accessibilityIdentifier("observer.sourceMetadata")
            HStack {
                Button(model.recording ? "Recording…" : "Start Recording") {
                    model.startRecording()
                }
                .disabled(model.recording)
                .accessibilityIdentifier("observer.start")
                Button("Stop") {
                    model.stopRecording()
                }
                .disabled(!model.recording)
                .accessibilityIdentifier("observer.stop")
            }
            Button("Clear Local Samples") {
                model.clearSamples()
            }
            .accessibilityIdentifier("observer.clear")
            Text("Samples stay in a bounded local buffer. Public evidence must use aggregate statistics only.")
                .font(.caption)
                .multilineTextAlignment(.center)
        }
        .padding()
    }
}
