import Foundation
@preconcurrency import CoreLocation
import LocationContracts

enum CurrentLocationError: Error, Equatable {
    case denied
    case unavailable
}

/// Bounded, explicit user-requested current location lookup. Updates stop as soon as a usable fix arrives.
@MainActor
final class CurrentLocationService: NSObject, CLLocationManagerDelegate {
    private var manager: CLLocationManager?
    private var continuation: CheckedContinuation<Coordinate, Error>?
    private var timeoutTask: Task<Void, Never>?
    private var allowSimulatedLocations = true

#if targetEnvironment(simulator)
    private var shouldAllowSimulatedLocations: Bool { true }
#else
    private var shouldAllowSimulatedLocations: Bool { allowSimulatedLocations }
#endif

    override init() {
        super.init()
    }

    private func ensureManager() -> CLLocationManager {
        if let manager { return manager }
        let created = CLLocationManager()
        created.delegate = self
        created.desiredAccuracy = kCLLocationAccuracyBest
        manager = created
        return created
    }

    func coordinateIfAuthorized(allowSimulated: Bool = false) async -> Coordinate? {
        let status = CLLocationManager().authorizationStatus
        guard status == .authorizedWhenInUse || status == .authorizedAlways else { return nil }
        return try? await coordinate(allowSimulated: allowSimulated)
    }

    func coordinate(allowSimulated: Bool = true) async throws -> Coordinate {
        guard continuation == nil else { throw CurrentLocationError.unavailable }
        allowSimulatedLocations = allowSimulated
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                self.continuation = continuation
                begin()
            }
        } onCancel: {
            Task { @MainActor in
                self.cancelPendingRequest()
            }
        }
    }

    private func begin() {
        timeoutTask?.cancel()
        timeoutTask = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 12_000_000_000)
            guard !Task.isCancelled else { return }
            self?.finish(.failure(CurrentLocationError.unavailable))
        }
        let locationManager = ensureManager()
        switch locationManager.authorizationStatus {
        case .notDetermined:
            locationManager.requestWhenInUseAuthorization()
        case .authorizedWhenInUse, .authorizedAlways:
            locationManager.startUpdatingLocation()
        case .denied, .restricted:
            finish(.failure(CurrentLocationError.denied))
        @unknown default:
            finish(.failure(CurrentLocationError.unavailable))
        }
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        Task { @MainActor in
            guard self.continuation != nil else { return }
            self.begin()
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let location = locations.last else { return }
        Task { @MainActor in
            let ageSeconds = -location.timestamp.timeIntervalSinceNow
            guard ageSeconds <= 10 else { return }
            if !self.shouldAllowSimulatedLocations,
               location.sourceInformation?.isSimulatedBySoftware == true {
                return
            }
            if let coordinate = try? Coordinate(latitude: location.coordinate.latitude, longitude: location.coordinate.longitude) {
                self.finish(.success(coordinate))
            } else {
                self.finish(.failure(CurrentLocationError.unavailable))
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        Task { @MainActor in
            self.finish(.failure(CurrentLocationError.unavailable))
        }
    }

    private func cancelPendingRequest() {
        timeoutTask?.cancel()
        timeoutTask = nil
        manager?.stopUpdatingLocation()
        guard let continuation else { return }
        self.continuation = nil
        continuation.resume(throwing: CancellationError())
    }

    private func finish(_ result: Result<Coordinate, Error>) {
        timeoutTask?.cancel()
        timeoutTask = nil
        manager?.stopUpdatingLocation()
        guard let continuation else { return }
        self.continuation = nil
        continuation.resume(with: result)
    }
}

extension SessionPhase {
    var allowsSimulatedCurrentLocation: Bool {
        switch self {
        case .preparing, .holding, .running, .paused, .awaitingBoundaryConfirmation, .reconnecting, .stopping:
            return true
        case .idle, .stopped, .unknown:
            return false
        }
    }
}
