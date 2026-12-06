import XCTest
@preconcurrency import Network
@testable import HostRelay
import LocationContracts

private actor FakeController: SessionControlling {
    private var heldCoordinate: Coordinate?
    private var startedTimeline: Timeline?
    private var startedRate: Double?
    private var replacedSuffix: TimelineLeg?
    private var paused = false

    func snapshot() async -> SessionSnapshot {
        SessionSnapshot(
            phase: startedTimeline != nil ? (paused ? .paused : .running) : (heldCoordinate != nil ? .holding : .idle),
            generation: 4,
            timelineRevision: startedTimeline == nil ? 0 : 2,
            legIndex: 0,
            legElapsedSeconds: 1.25,
            planned: startedTimeline?.legs.first?.knots.first,
            lastAcknowledgedCoordinate: heldCoordinate,
            lastAcknowledgedSequence: heldCoordinate == nil ? nil : 7,
            isPreviewOnly: false,
            stopOutcome: nil,
            message: "fake"
        )
    }

    func hold(_ coordinate: Coordinate) async throws {
        heldCoordinate = coordinate
    }

    func start(_ timeline: Timeline, playbackRate: Double) async throws {
        guard timeline.legs.count == 1 else { throw ContractError.invalidTimeline }
        startedTimeline = timeline
        startedRate = playbackRate
        paused = false
    }

    func pause() async {
        paused = true
    }

    func resume() async throws {
        guard paused else { throw ContractError.invalidInput }
        paused = false
    }

    func confirmNextLeg() async throws {
        throw ContractError.notImplemented
    }

    func stopAndClear() async -> StopOutcome {
        heldCoordinate = nil
        startedTimeline = nil
        paused = false
        return .serviceAcknowledged
    }

    func drivingSpliceAnchor(leadSeconds: Double) async throws -> DrivingSpliceAnchor {
        guard leadSeconds > 0 else { throw ContractError.invalidInput }
        let frame = PlaybackFrame(elapsedSeconds: 1, coordinate: try Coordinate(latitude: 37, longitude: -122), distanceMeters: 1)
        return DrivingSpliceAnchor(generation: 4, revision: 2, frame: frame)
    }

    func replaceDrivingRemainder(anchor: DrivingSpliceAnchor, suffix: TimelineLeg) async throws {
        guard anchor.revision == 2 else { throw ContractError.staleProposal }
        replacedSuffix = suffix
    }

    func observedStartedRate() -> Double? { startedRate }
    func observedTimeline() -> Timeline? { startedTimeline }
    func observedSuffix() -> TimelineLeg? { replacedSuffix }
}

final class HostRelayTests: XCTestCase {
    func testEndpointClientConnectsUsingNetworkEndpoint() async throws {
        let server = HostRelayServer(session: FakeController(), token: "endpoint-token", port: 0)
        let port = try await server.start()
        let endpointPort = try XCTUnwrap(NWEndpoint.Port(rawValue: port))
        let endpoint = NWEndpoint.hostPort(
            host: NWEndpoint.Host("127.0.0.1"),
            port: endpointPort
        )
        let client = HostRelayClient(endpoint: endpoint, token: "endpoint-token")
        defer { Task { await server.cancel() } }

        let snapshot = try await client.validateConnection()

        XCTAssertEqual(snapshot.phase, .idle)
        await client.disconnect()
    }

    func testLoopbackRelayRoundTripsSessionContract() async throws {
        let controller = FakeController()
        let server = HostRelayServer(session: controller, token: "correct-token", port: 0)
        let port = try await server.start()
        let client = HostRelayClient(host: "127.0.0.1", port: port, token: "correct-token")
        defer { Task { await server.cancel() } }

        let coordinate = try Coordinate(latitude: 37.3349, longitude: -122.0090)
        try await client.hold(coordinate)
        let snapshot = await client.snapshot()
        XCTAssertEqual(snapshot.phase, .holding)
        XCTAssertEqual(snapshot.generation, 4)
        XCTAssertEqual(snapshot.lastAcknowledgedSequence, 7)
        XCTAssertEqual(snapshot.message, "fake")
        XCTAssertFalse(snapshot.isPreviewOnly)

        let frameA = PlaybackFrame(
            elapsedSeconds: 0,
            coordinate: coordinate,
            distanceMeters: 0,
            modeledSpeedMPS: 4.25,
            modeledCourseDegrees: 91.5
        )
        let frameB = PlaybackFrame(
            elapsedSeconds: 2.5,
            coordinate: try Coordinate(latitude: 37.3350, longitude: -122.0091),
            distanceMeters: 12.75,
            modeledSpeedMPS: 5.5,
            modeledCourseDegrees: 180.25
        )
        let timeline = try Timeline(
            source: .recordedGPX,
            legs: [TimelineLeg(knots: [frameA, frameB], sourceGapBeforeSeconds: 0.75)]
        )
        try await client.start(timeline, playbackRate: 1.5)

        let observedTimeline = await controller.observedTimeline()
        let observedRate = await controller.observedStartedRate()
        XCTAssertEqual(observedRate, 1.5)
        XCTAssertEqual(observedTimeline?.source, .recordedGPX)
        XCTAssertEqual(observedTimeline?.legs.first?.sourceGapBeforeSeconds, 0.75)
        XCTAssertEqual(observedTimeline?.legs.first?.knots.count, 2)
        XCTAssertEqual(observedTimeline?.legs.first?.knots.last?.modeledSpeedMPS, 5.5)
        XCTAssertEqual(observedTimeline?.legs.first?.knots.last?.modeledCourseDegrees, 180.25)

        await client.pause()
        let pausedPhase = await client.snapshot().phase
        XCTAssertEqual(pausedPhase, .paused)
        try await client.resume()
        let runningPhase = await client.snapshot().phase
        XCTAssertEqual(runningPhase, .running)

        let anchor = try await client.drivingSpliceAnchor(leadSeconds: 0.5)
        XCTAssertEqual(anchor.generation, 4)
        XCTAssertEqual(anchor.revision, 2)
        try await client.replaceDrivingRemainder(anchor: anchor, suffix: timeline.legs[0])
        let suffixCount = await controller.observedSuffix()?.knots.count
        XCTAssertEqual(suffixCount, 2)

        let stopOutcome = await client.stopAndClear()
        XCTAssertEqual(stopOutcome, .serviceAcknowledged)
        let finalPhase = await client.snapshot().phase
        XCTAssertEqual(finalPhase, .idle)
    }

    func testTwelveSequentialConnectionsExceedFormerListenerLimit() async throws {
        let server = HostRelayServer(session: FakeController(), token: "correct-token", port: 0)
        let port = try await server.start()
        defer { Task { await server.cancel() } }

        for _ in 0..<12 {
            let client = HostRelayClient(host: "127.0.0.1", port: port, token: "correct-token")
            let snapshot = try await client.validateConnection()
            XCTAssertEqual(snapshot.phase, .idle)
            await client.disconnect()
        }
    }

    func testNinthConcurrentConnectionEvictsOldestAndRemainsUsable() async throws {
        let server = HostRelayServer(session: FakeController(), token: "correct-token", port: 0)
        let port = try await server.start()
        defer { Task { await server.cancel() } }

        let clients = (0..<9).map { _ in
            HostRelayClient(host: "127.0.0.1", port: port, token: "correct-token")
        }
        for client in clients {
            let snapshot = try await client.validateConnection()
            XCTAssertEqual(snapshot.phase, .idle)
        }

        var oldestWasCancelled = false
        do {
            _ = try await clients[0].validateConnection()
        } catch {
            oldestWasCancelled = true
        }
        XCTAssertTrue(oldestWasCancelled)
        let newestSnapshot = try await clients[8].validateConnection()
        XCTAssertEqual(newestSnapshot.phase, .idle)

        for client in clients {
            await client.disconnect()
        }
    }

    func testClientReconnectsAfterServerRestartsOnSamePort() async throws {
        let server = HostRelayServer(session: FakeController(), token: "correct-token", port: 0)
        let port = try await server.start()
        defer { Task { await server.cancel() } }
        let client = HostRelayClient(host: "127.0.0.1", port: port, token: "correct-token")

        let initialSnapshot = try await client.validateConnection()
        XCTAssertEqual(initialSnapshot.phase, .idle)
        await server.cancel()
        let unavailable = await client.snapshot()
        XCTAssertEqual(unavailable.message, HostRelayClient.unavailableSnapshotMessage)

        let replacement = HostRelayServer(session: FakeController(), token: "correct-token", port: port)
        _ = try await replacement.start()
        defer { Task { await replacement.cancel() } }
        let reconnected = try await client.validateConnection()
        XCTAssertEqual(reconnected.phase, .idle)
        await client.disconnect()
    }

    func testAuthenticatedWireDoesNotExposeTokenAsCleartext() throws {
        let token = "secret-token-material"
        let request = HostRelayRequest(id: 9, token: token, method: .snapshot)
        let wire = try HostRelayWire.encodeAuthenticated(request, token: token)
        let text = String(decoding: wire, as: UTF8.self)
        XCTAssertFalse(text.contains(token))
        XCTAssertThrowsError(try HostRelayWire.decode(HostRelayRequest.self, line: wire.dropLast()))
        let decoded = try HostRelayWire.decodeAuthenticated(HostRelayRequest.self, line: wire.dropLast(), token: token)
        XCTAssertEqual(decoded.id, 9)
        XCTAssertEqual(decoded.method, .snapshot)
    }

    func testWrongTokenIsRejectedBeforeSessionOperation() async throws {
        let controller = FakeController()
        let server = HostRelayServer(session: controller, token: "correct-token", port: 0)
        let port = try await server.start()
        let badClient = HostRelayClient(host: "127.0.0.1", port: port, token: "wrong-token")
        defer { Task { await server.cancel() } }

        do {
            try await badClient.hold(try Coordinate(latitude: 37, longitude: -122))
            XCTFail("wrong token must be rejected")
        } catch let error as ContractError {
            XCTAssertEqual(error, .notAuthorized)
        } catch {
            XCTFail("unexpected error \(error)")
        }
        let badSnapshotPhase = await badClient.snapshot().phase
        XCTAssertEqual(badSnapshotPhase, .unknown)
    }

    func testContractErrorKindsSurviveRelay() async throws {
        let controller = FakeController()
        let server = HostRelayServer(session: controller, token: "token", port: 0)
        let port = try await server.start()
        let client = HostRelayClient(host: "127.0.0.1", port: port, token: "token")
        defer { Task { await server.cancel() } }

        do {
            _ = try await client.drivingSpliceAnchor(leadSeconds: 0)
            XCTFail("invalid lead must be rejected")
        } catch let error as ContractError {
            XCTAssertEqual(error, .invalidInput)
        } catch {
            XCTFail("unexpected error \(error)")
        }

        let goodFrame = PlaybackFrame(elapsedSeconds: 0, coordinate: try Coordinate(latitude: 37, longitude: -122), distanceMeters: 0)
        let anchor = DrivingSpliceAnchor(generation: 4, revision: 99, frame: goodFrame)
        let suffix = try TimelineLeg(knots: [goodFrame])
        do {
            try await client.replaceDrivingRemainder(anchor: anchor, suffix: suffix)
            XCTFail("stale anchor must be rejected")
        } catch let error as ContractError {
            XCTAssertEqual(error, .staleProposal)
        } catch {
            XCTFail("unexpected error \(error)")
        }
    }
}
