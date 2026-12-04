import XCTest
import Foundation
import LocationContracts
@testable import DrivingCore

final class RoutePolicyTests: XCTestCase, @unchecked Sendable {
    private func configuration(
        credential: String = "test-credential",
        policy: RouteContentPolicy = testPolicy()
    ) throws -> MapboxConfiguration {
        try MapboxConfiguration(
            credential: credential,
            approvedHost: "api.mapbox.com",
            profile: "mapbox/driving-traffic",
            policy: policy,
            now: { Date(timeIntervalSince1970: 1_700_000_123) }
        )
    }

    private func request() throws -> RouteRequest {
        RouteRequest(
            origin: try testCoordinate(0, 0),
            destination: try testCoordinate(0, 0.02),
            waypoints: [try testCoordinate(0, 0.01)]
        )
    }

    func testUnauthorizedProviderMakesZeroRequests() async throws {
        let client = FakeHTTPClient(behavior: .response(HTTPResponse(statusCode: 200, data: Data(syntheticMapboxJSON().utf8))))
        let provider = MapboxRoutingProvider(configuration: try configuration(policy: testPolicy(authorized: false)), httpClient: client)
        await assertAsyncThrows({
            _ = try await provider.route(self.request())
        }) {
            XCTAssertEqual($0 as? DrivingError, .unauthorizedContent)
        }
        let count = await client.requestCount
        XCTAssertEqual(count, 0)
    }

    func testMissingTokenMakesZeroRequests() async throws {
        let client = FakeHTTPClient(behavior: .response(HTTPResponse(statusCode: 200, data: Data(syntheticMapboxJSON().utf8))))
        XCTAssertThrowsError(try configuration(credential: "")) {
            XCTAssertEqual($0 as? DrivingError, .missingCredential)
        }
        let count = await client.requestCount
        XCTAssertEqual(count, 0)
    }

    func testValidAuthorizedFixtureBuildsHTTPSRequest() async throws {
        let body = Data(syntheticMapboxJSON().utf8)
        let client = FakeHTTPClient(behavior: .response(HTTPResponse(statusCode: 200, data: body)))
        let provider = MapboxRoutingProvider(configuration: try configuration(), httpClient: client)
        let route = try await provider.route(request())
        XCTAssertEqual(route.annotations.count, 3)
        XCTAssertEqual(route.retrievedAt, Date(timeIntervalSince1970: 1_700_000_123))
        let requests = await client.requests
        XCTAssertEqual(requests.count, 1)
        let url = try XCTUnwrap(URL(string: requests[0]))
        XCTAssertEqual(url.scheme, "https")
        XCTAssertEqual(url.host, "api.mapbox.com")
        XCTAssertTrue(url.path.contains("mapbox/driving-traffic"))
        XCTAssertTrue(url.path.contains("0.0,0.0;0.01,0.0;0.02,0.0") || url.path.contains("0,0;0.01,0;0.02,0"))
        let query = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false)).queryItems ?? []
        XCTAssertEqual(query.first(where: { $0.name == "geometries" })?.value, "geojson")
        XCTAssertEqual(query.first(where: { $0.name == "overview" })?.value, "full")
        XCTAssertEqual(query.first(where: { $0.name == "annotations" })?.value, "distance,duration,speed,congestion,maxspeed,closure")
        XCTAssertNotNil(query.first(where: { $0.name == "access_token" })?.value)
    }

    func testProviderErrorsDoNotLeakToken() async throws {
        let token = "secret-token-that-must-not-leak"
        let client = FakeHTTPClient(behavior: .failure(NSError(domain: token, code: 1)))
        let provider = MapboxRoutingProvider(configuration: try configuration(credential: token), httpClient: client)
        await assertAsyncThrows({
            _ = try await provider.route(self.request())
        }) { error in
            XCTAssertEqual(error as? DrivingError, .transportFailure)
            XCTAssertFalse(error.localizedDescription.contains(token))
        }
    }

    func testCancelledRequestNotPublished() async throws {
        let client = FakeHTTPClient(behavior: .failure(ContractError.cancelled))
        let provider = MapboxRoutingProvider(configuration: try configuration(), httpClient: client)
        await assertAsyncThrows({
            _ = try await provider.route(self.request())
        }) {
            XCTAssertEqual($0 as? ContractError, .cancelled)
        }
    }

    func testNonTrafficProfileUsesNonLiveEstimate() async throws {
        let client = FakeHTTPClient(behavior: .response(HTTPResponse(statusCode: 200, data: Data(syntheticMapboxJSON().utf8))))
        let configuration = try MapboxConfiguration(
            credential: "token",
            approvedHost: "api.mapbox.com",
            profile: "mapbox/driving",
            policy: testPolicy(),
            now: { Date(timeIntervalSince1970: 1_700_000_123) }
        )
        let provider = MapboxRoutingProvider(configuration: configuration, httpClient: client)
        let route = try await provider.route(request())
        XCTAssertTrue(route.annotations.allSatisfy { $0.provenance == .nonLiveEstimate })
    }

    func testHTTPStatusMapping() async throws {
        for (status, expected) in [(401, DrivingError.providerUnauthorized), (403, DrivingError.providerUnauthorized), (429, DrivingError.providerRateLimited), (500, DrivingError.providerFailure)] {
            let client = FakeHTTPClient(behavior: .response(HTTPResponse(statusCode: status, data: Data())))
            let provider = MapboxRoutingProvider(configuration: try configuration(), httpClient: client)
            await assertAsyncThrows({
                _ = try await provider.route(self.request())
            }) {
                XCTAssertEqual($0 as? DrivingError, expected)
            }
        }
    }

    func testUnapprovedHostCannotReceiveToken() {
        XCTAssertThrowsError(try MapboxConfiguration(
            credential: "test-only", approvedHost: "example.invalid", profile: "mapbox/driving-traffic", policy: testPolicy()
        )) {
            XCTAssertEqual($0 as? DrivingError, .invalidRequest)
        }
    }

    func testHTTPClientRejectsNonHTTPSBeforeNetwork() async throws {
        let client = URLSessionHTTPClient()
        let url = try XCTUnwrap(URL(string: "http://example.invalid/route"))
        await assertAsyncThrows({
            _ = try await client.get(URLRequest(url: url))
        }) {
            XCTAssertEqual($0 as? DrivingError, .invalidRequest)
        }
    }

    func testRejectsTooManyWaypointsBeforeRequest() async throws {
        let origin = try testCoordinate(0, 0)
        let destination = try testCoordinate(0, 0.1)
        let waypoints = try (0..<24).map { try testCoordinate(0, 0.001 + Double($0) * 0.001) }
        let client = FakeHTTPClient(behavior: .response(HTTPResponse(statusCode: 200, data: Data(syntheticMapboxJSON().utf8))))
        let provider = MapboxRoutingProvider(configuration: try configuration(), httpClient: client)
        await assertAsyncThrows({
            _ = try await provider.route(RouteRequest(origin: origin, destination: destination, waypoints: waypoints))
        }) {
            XCTAssertEqual($0 as? DrivingError, .invalidRequest)
        }
        let count = await client.requestCount
        XCTAssertEqual(count, 0)
    }
}
