import XCTest
import LocationContracts
import DeviceRuntime

private actor FakeDeveloperTransport: DeveloperTransport {
    enum Call: Equatable { case prepare, set(UInt64), clear, close }
    var preparation = DeviceTransportPreparation(authorizedDevice: true, locationServiceAvailable: true)
    var prepareError: Error?
    var setError: Error?
    var acknowledgement = true
    var delayNanoseconds: UInt64 = 0
    var prepareDelayNanoseconds: UInt64 = 0
    let clock: ManualClock?
    private(set) var calls: [Call] = []
    private(set) var inFlight = 0
    private(set) var maximumInFlight = 0

    init(clock: ManualClock? = nil) { self.clock = clock }
    func prepare() async throws -> DeviceTransportPreparation {
        calls.append(.prepare)
        if prepareDelayNanoseconds > 0, let clock { try await clock.sleep(untilNanoseconds: prepareDelayNanoseconds) }
        if let prepareError { throw prepareError }
        return preparation
    }
    func setCoordinate(_ coordinate: Coordinate, operationID: UInt64) async throws -> DeviceTransportAcknowledgement {
        calls.append(.set(operationID))
        inFlight += 1
        maximumInFlight = max(maximumInFlight, inFlight)
        defer { inFlight -= 1 }
        if delayNanoseconds > 0, let clock { try await clock.sleep(untilNanoseconds: delayNanoseconds) }
        if let setError { throw setError }
        return DeviceTransportAcknowledgement(acknowledged: acknowledgement)
    }
    func clear() async throws -> DeviceTransportAcknowledgement {
        calls.append(.clear)
        return DeviceTransportAcknowledgement(acknowledged: acknowledgement)
    }
    func close() async { calls.append(.close) }
    func recordedCalls() -> [Call] { calls }
    func maximumInFlightCount() -> Int { maximumInFlight }
}

final class DeviceServiceBackendTests: XCTestCase, @unchecked Sendable {
    func testPrepareFailure() async {
        let transport = FakeDeveloperTransport()
        await transport.setPreparation(DeviceTransportPreparation(authorizedDevice: true, locationServiceAvailable: false))
        let backend = DeviceServiceBackend(transport: transport, clock: ManualClock())
        await expectAsyncThrows { try await backend.prepare() } verify: { error in
            XCTAssertEqual(error as? RuntimeError, .backendUnavailable)
        }
    }

    func testWrongDeviceRejected() async {
        let transport = FakeDeveloperTransport()
        await transport.setPreparation(DeviceTransportPreparation(authorizedDevice: false, locationServiceAvailable: true))
        let backend = DeviceServiceBackend(transport: transport, clock: ManualClock())
        await expectAsyncThrows { try await backend.prepare() } verify: { error in
            XCTAssertEqual(error as? RuntimeError, .backendUnavailable)
        }
    }

    func testSetRequiresPrepared() async {
        let backend = DeviceServiceBackend(transport: FakeDeveloperTransport(), clock: ManualClock())
        await expectAsyncThrows { try await backend.setCoordinate(try runtimeCoordinate(), sequence: 0) } verify: { error in
            XCTAssertEqual(error as? ContractError, .disconnected)
        }
    }

    func testAdapterSerializes() async throws {
        let clock = ManualClock()
        let transport = FakeDeveloperTransport(clock: clock)
        await transport.setDelayNanoseconds(100_000_000)
        let backend = DeviceServiceBackend(transport: transport, clock: clock)
        _ = try await backend.prepare()
        let first = Task { try await backend.setCoordinate(try runtimeCoordinate(), sequence: 0) }
        let second = Task { try await backend.setCoordinate(try runtimeCoordinate(), sequence: 1) }
        try await clock.advance(to: 100_000_000)
        _ = try await first.value
        try await clock.advance(to: 200_000_000)
        _ = try await second.value
        let maximum = await transport.maximumInFlightCount()
        XCTAssertEqual(maximum, 1)
    }

    func testClearBeforeClose() async throws {
        let transport = FakeDeveloperTransport()
        let backend = DeviceServiceBackend(transport: transport, clock: ManualClock())
        _ = try await backend.prepare()
        _ = try await backend.clear()
        await backend.disconnect()
        let calls = await transport.recordedCalls()
        XCTAssertEqual(calls, [.prepare, .clear, .close])
    }

    func testTimeoutQuarantinesChannel() async throws {
        let clock = ManualClock()
        let transport = FakeDeveloperTransport(clock: clock)
        await transport.setDelayNanoseconds(4_000_000_000)
        let backend = DeviceServiceBackend(transport: transport, clock: clock)
        _ = try await backend.prepare()
        let write = Task { try await backend.setCoordinate(try runtimeCoordinate(), sequence: 0) }
        let registered = await pumpUntil { await clock.waiterCount() >= 2 }
        XCTAssertTrue(registered)
        try await clock.advance(by: 3_000_000_000)
        await expectAsyncThrows { try await write.value } verify: { error in
            XCTAssertEqual(error as? ContractError, .timedOut)
        }
        await expectAsyncThrows { try await backend.setCoordinate(try runtimeCoordinate(), sequence: 1) } verify: { error in
            XCTAssertEqual(error as? RuntimeError, .backendUnavailable)
        }
    }

    func testTransientRecoveryResetsQuarantineBeforePreparingAgain() async throws {
        let transport = FakeDeveloperTransport()
        await transport.setSetError(ContractError.timedOut)
        let backend = DeviceServiceBackend(transport: transport, clock: ManualClock())
        _ = try await backend.prepare()
        await expectAsyncThrows {
            try await backend.setCoordinate(try runtimeCoordinate(), sequence: 0)
        } verify: { error in
            XCTAssertEqual(error as? ContractError, .timedOut)
        }
        await expectAsyncThrows { try await backend.prepare() } verify: { error in
            XCTAssertEqual(error as? RuntimeError, .backendUnavailable)
        }

        try await backend.resetForTransientRecovery()
        let capabilities = try await backend.prepare()
        XCTAssertTrue(capabilities.canSetCoordinate)
        let calls = await transport.recordedCalls()
        XCTAssertEqual(calls, [.prepare, .set(1), .close, .prepare])
    }

    func testQueuedSetCannotReuseQuarantinedChannel() async throws {
        let clock = ManualClock()
        let transport = FakeDeveloperTransport(clock: clock)
        await transport.setDelayNanoseconds(4_000_000_000)
        let backend = DeviceServiceBackend(transport: transport, clock: clock)
        _ = try await backend.prepare()
        let first = Task { try await backend.setCoordinate(try runtimeCoordinate(), sequence: 0) }
        let registered = await pumpUntil { await clock.waiterCount() >= 2 }
        XCTAssertTrue(registered)
        let second = Task { try await backend.setCoordinate(try runtimeCoordinate(), sequence: 1) }
        try await clock.advance(by: 3_000_000_000)
        await expectAsyncThrows { try await first.value }
        await expectAsyncThrows { try await second.value }
        let calls = await transport.recordedCalls()
        XCTAssertEqual(calls, [.prepare, .set(1)])
    }

    func testDisconnectIdempotent() async throws {
        let transport = FakeDeveloperTransport()
        let backend = DeviceServiceBackend(transport: transport, clock: ManualClock())
        await backend.disconnect()
        await backend.disconnect()
        let calls = await transport.recordedCalls()
        XCTAssertEqual(calls.filter { $0 == .close }.count, 1)
    }

    func testCloseDuringPrepareQuarantinesChannel() async throws {
        let clock = ManualClock()
        let transport = FakeDeveloperTransport(clock: clock)
        await transport.setPrepareDelayNanoseconds(4_000_000_000)
        let backend = DeviceServiceBackend(transport: transport, clock: clock)
        let prepare = Task { try await backend.prepare() }
        let registered = await pumpUntil { await clock.waiterCount() >= 2 }
        XCTAssertTrue(registered)
        await backend.disconnect()
        try await clock.advance(by: 4_000_000_000)
        await expectAsyncThrows { try await prepare.value }
        await expectAsyncThrows { try await backend.prepare() } verify: { error in
            XCTAssertEqual(error as? RuntimeError, .backendUnavailable)
        }
    }

    func testCloseDuringWriteQuarantinesChannel() async throws {
        let clock = ManualClock()
        let transport = FakeDeveloperTransport(clock: clock)
        await transport.setDelayNanoseconds(1_000_000_000)
        let backend = DeviceServiceBackend(transport: transport, clock: clock)
        _ = try await backend.prepare()
        let write = Task { try await backend.setCoordinate(try runtimeCoordinate(), sequence: 0) }
        let registered = await pumpUntil { await clock.waiterCount() >= 2 }
        XCTAssertTrue(registered)
        await backend.disconnect()
        try await clock.advance(by: 1_000_000_000)
        await expectAsyncThrows { try await write.value }
        await expectAsyncThrows { try await backend.prepare() } verify: { error in
            XCTAssertEqual(error as? RuntimeError, .backendUnavailable)
        }
    }

    func testErrorRedaction() async {
        let transport = FakeDeveloperTransport()
        await transport.setSetError(NSError(domain: "private-token-secret-udid", code: 1))
        let backend = DeviceServiceBackend(transport: transport, clock: ManualClock())
        _ = try? await backend.prepare()
        await expectAsyncThrows { try await backend.setCoordinate(try runtimeCoordinate(), sequence: 0) } verify: { error in
            guard let runtimeError = error as? RuntimeError else { return XCTFail("expected static runtime error") }
            XCTAssertFalse(runtimeError.userMessage.contains("private-token-secret-udid"))
        }
    }

    func testPreviewOrderingAndTruthfulness() async throws {
        let preview = PreviewBackend()
        await expectAsyncThrows { try await preview.setCoordinate(try runtimeCoordinate(), sequence: 0) } verify: { error in
            XCTAssertEqual(error as? ContractError, .disconnected)
        }
        let capabilities = try await preview.prepare()
        XCTAssertTrue(capabilities.isPreviewOnly)
        let receipt = try await preview.setCoordinate(try runtimeCoordinate(), sequence: 7)
        XCTAssertEqual(receipt.sequence, 7)
        XCTAssertFalse(receipt.serviceAcknowledged)
        let outcome = try await preview.clear()
        XCTAssertEqual(outcome, .previewStopped)
        let inactive = try await preview.clear()
        XCTAssertEqual(inactive, .notActive)
    }

    func testPairingValidationRedactsDeviceAndBoundsSize() async throws {
        let store = InMemoryPairingStore()
        let validDevice = "0123456789abcdef"
        try await store.replace(data: Data([1, 2, 3]), deviceID: validDevice)
        let loaded = try await store.load(deviceID: validDevice)
        XCTAssertEqual(loaded, Data([1, 2, 3]))
        await expectAsyncThrows { try await store.replace(data: Data(repeating: 0, count: 65_537), deviceID: validDevice) } verify: { error in
            XCTAssertEqual(error as? RuntimeError, .invalidPairingRecord)
        }
        try await store.delete(deviceID: validDevice)
        let missing = try await store.load(deviceID: validDevice)
        XCTAssertNil(missing)
    }
}

private extension FakeDeveloperTransport {
    func setPreparation(_ value: DeviceTransportPreparation) { preparation = value }
    func setSetError(_ value: Error?) { setError = value }
    func setDelayNanoseconds(_ value: UInt64) { delayNanoseconds = value }
    func setPrepareDelayNanoseconds(_ value: UInt64) { prepareDelayNanoseconds = value }
}
