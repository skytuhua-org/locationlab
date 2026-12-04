import Foundation
import LocationContracts
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct MapboxConfiguration: Sendable {
    public let credential: String
    public let approvedHost: String
    public let profile: String
    public let policy: RouteContentPolicy
    public let now: @Sendable () -> Date

    public init(
        credential: String,
        approvedHost: String,
        profile: String,
        policy: RouteContentPolicy,
        now: @escaping @Sendable () -> Date = Date.init
    ) throws {
        guard !credential.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw DrivingError.missingCredential
        }
        // The approved endpoint is fixed for this adapter; never send a token to another host.
        guard approvedHost == "api.mapbox.com" else { throw DrivingError.invalidRequest }
        guard ["mapbox/driving-traffic", "mapbox/driving"].contains(profile) else {
            throw DrivingError.invalidRequest
        }
        self.credential = credential
        self.approvedHost = approvedHost
        self.profile = profile
        self.policy = policy
        self.now = now
    }
}

/// Optional provider adapter. Construction of this type does not authorize use;
/// policy and credential gates are evaluated before a URL is constructed or any
/// request is sent. Production composition continues to use UnavailableRoutingProvider
/// unless owner authorization is explicitly supplied.
public struct MapboxRoutingProvider: RoutingProvider {
    public static let maximumTotalCoordinates = 25

    private let configuration: MapboxConfiguration
    private let httpClient: any HTTPClient

    public init(configuration: MapboxConfiguration, httpClient: any HTTPClient) {
        self.configuration = configuration
        self.httpClient = httpClient
    }

    public func route(_ request: RouteRequest) async throws -> RoutePlan {
        guard !Task.isCancelled else { throw ContractError.cancelled }
        guard configuration.policy.simulationAuthorized else { throw DrivingError.unauthorizedContent }
        let coordinates = [request.origin] + request.waypoints + [request.destination]
        guard coordinates.count <= Self.maximumTotalCoordinates else { throw DrivingError.invalidRequest }
        guard coordinates.count > 2 || request.origin.distance(to: request.destination) > 0.001 else {
            throw DrivingError.invalidRequest
        }

        var components = URLComponents()
        components.scheme = "https"
        components.host = configuration.approvedHost
        components.path = "/directions/v5/\(configuration.profile)/" + coordinates.map(formatCoordinate).joined(separator: ";")
        components.queryItems = [
            URLQueryItem(name: "access_token", value: configuration.credential),
            URLQueryItem(name: "geometries", value: "geojson"),
            URLQueryItem(name: "overview", value: "full"),
            URLQueryItem(name: "annotations", value: configuration.profile == "mapbox/driving-traffic"
                ? "distance,duration,speed,congestion,maxspeed,closure" : "distance,duration,speed,maxspeed"),
            URLQueryItem(name: "steps", value: "false")
        ]
        guard let url = components.url, url.scheme == "https", url.host == configuration.approvedHost else {
            throw DrivingError.invalidRequest
        }

        var urlRequest = URLRequest(url: url)
        urlRequest.httpMethod = "GET"
        urlRequest.timeoutInterval = 15
        urlRequest.cachePolicy = .reloadIgnoringLocalCacheData

        let response: HTTPResponse
        do {
            response = try await httpClient.get(urlRequest)
        } catch let error as ContractError {
            throw error
        } catch let error as DrivingError {
            throw error
        } catch {
            if Task.isCancelled { throw ContractError.cancelled }
            throw DrivingError.transportFailure
        }

        guard !Task.isCancelled else { throw ContractError.cancelled }
        switch response.statusCode {
        case 200..<300:
            do {
                let provenance: TrafficProvenance = configuration.profile == "mapbox/driving-traffic" ? .estimatedTraffic : .nonLiveEstimate
                return try RouteNormalizer.normalize(
                    data: response.data,
                    retrievedAt: configuration.now(),
                    policy: configuration.policy,
                    provenance: provenance
                )
            } catch let error as DrivingError {
                throw error
            } catch {
                throw DrivingError.malformedResponse
            }
        case 401, 403:
            throw DrivingError.providerUnauthorized
        case 429:
            throw DrivingError.providerRateLimited
        default:
            throw DrivingError.providerFailure
        }
    }

    private func formatCoordinate(_ coordinate: Coordinate) -> String {
        "\(formatDecimal(coordinate.longitude)),\(formatDecimal(coordinate.latitude))"
    }

    private func formatDecimal(_ value: Double) -> String {
        var text = String(format: "%.7f", locale: Locale(identifier: "en_US_POSIX"), value)
        while text.contains(".") && text.hasSuffix("0") { text.removeLast() }
        if text.hasSuffix(".") { text.removeLast() }
        return text == "-0" ? "0" : text
    }
}
