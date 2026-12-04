import Foundation
@preconcurrency import MapKit
import LocationContracts

struct PlaceSearchResult: Identifiable, Equatable, Sendable {
    let id: UUID
    let name: String
    let coordinate: Coordinate

    init(id: UUID = UUID(), name: String, coordinate: Coordinate) {
        self.id = id
        self.name = String(name.prefix(120))
        self.coordinate = coordinate
    }
}

enum PlaceSearchError: Error, Equatable {
    case emptyQuery
    case noResults
    case unavailable
    case cancelled
}

/// Explicit user-submitted MapKit search. It never requests or uses the phone's current location.
@MainActor
final class PlaceSearchService {
    private var activeSearch: MKLocalSearch?
    private var generation: UInt64 = 0

    func cancel() {
        generation &+= 1
        activeSearch?.cancel()
        activeSearch = nil
    }

    func search(query: String) async throws -> [PlaceSearchResult] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { throw PlaceSearchError.emptyQuery }
        cancel()
        let operationGeneration = generation

        let request = MKLocalSearch.Request()
        request.naturalLanguageQuery = trimmed
        let search = MKLocalSearch(request: request)
        activeSearch = search

        do {
            let response = try await search.start()
            guard operationGeneration == generation, !Task.isCancelled else { throw PlaceSearchError.cancelled }
            let results = response.mapItems.compactMap { item -> PlaceSearchResult? in
                let location = item.placemark.coordinate
                guard let coordinate = try? Coordinate(latitude: location.latitude, longitude: location.longitude) else { return nil }
                return PlaceSearchResult(name: item.name ?? "Unnamed place", coordinate: coordinate)
            }
            guard !results.isEmpty else { throw PlaceSearchError.noResults }
            return results
        } catch let error as PlaceSearchError {
            throw error
        } catch {
            if Task.isCancelled { throw PlaceSearchError.cancelled }
            throw PlaceSearchError.unavailable
        }
    }
}
