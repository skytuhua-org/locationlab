import Foundation
@preconcurrency import CoreLocation
import LocationContracts

enum CurrentLocationError: Error, Equatable {
    case denied
    case unavailable
}

/// One-shot, explicit user-requested current location lookup. It never starts continuous updates.
@MainActor
final class CurrentLocationService: NSObject, CLLocationManagerDelegate {
    private let manager = CLLocationManager()
    private var continuation: CheckedContinuation<Coordinate, Error>?
    private var timeoutTask: Task<Void, Never>?

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBest
    }

    func coordinate() async throws -> Coordinate {
        guard continuation == nil else { throw CurrentLocationError.unavailable }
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
        switch manager.authorizationStatus {
        case .notDetermined:
            manager.requestWhenInUseAuthorization()
        case .authorizedWhenInUse, .authorizedAlways:
            manager.requestLocation()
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
        guard let continuation else { return }
        self.continuation = nil
        continuation.resume(throwing: CancellationError())
    }

    private func finish(_ result: Result<Coordinate, Error>) {
        timeoutTask?.cancel()
        timeoutTask = nil
        guard let continuation else { return }
        self.continuation = nil
        continuation.resume(with: result)
    }
}
