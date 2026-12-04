import XCTest
import LocationContracts
@testable import DeviceRuntime

private actor FakeSimctlRunner: ExternalCommandRunning {
    struct Invocation: Equatable, Sendable { let arguments: [String] }
    private var invocations: [Invocation] = []
    private var results: [ExternalCommandResult]
    init(results: [ExternalCommandResult]) { self.results = results }
    func run(arguments: [String]) async throws -> ExternalCommandResult {
        invocations.append(Invocation(arguments: arguments))
        guard !results.isEmpty else { throw RuntimeError.backendUnavailable }
        return results.removeFirst()
    }
    func recordedInvocations() -> [Invocation] { invocations }
}

final class SimctlDeveloperTransportTests: XCTestCase {
    private let devicesJSON = #"{"devices":{"com.apple.CoreSimulator.SimRuntime.iOS-26-5":[{"udid":"ABC","state":"Booted","isAvailable":true,"deviceTypeIdentifier":"com.apple.CoreSimulator.SimDeviceType.iPhone-17"}]}}"#

    func testPrepareRequiresBootedSimulator() async {
        let runner = FakeSimctlRunner(results: [ExternalCommandResult(exitStatus: 0, standardOutput: devicesJSON, standardError: "")])
        let transport = SimctlDeveloperTransport(deviceID: "ABC", runner: runner)
        let preparation = try? await transport.prepare()
        XCTAssertEqual(preparation, DeviceTransportPreparation(authorizedDevice: true, locationServiceAvailable: true))
    }

    func testPrepareRejectsShutdownSimulator() async {
        let json = devicesJSON.replacingOccurrences(of: "Booted", with: "Shutdown")
        let transport = SimctlDeveloperTransport(deviceID: "ABC", runner: FakeSimctlRunner(results: [ExternalCommandResult(exitStatus: 0, standardOutput: json, standardError: "")]))
        await XCTAssertAsyncThrowsError({ try await transport.prepare() })
    }

    func testSetAndClearUseExpectedLocationCommands() async throws {
        let success = ExternalCommandResult(exitStatus: 0, standardOutput: "", standardError: "")
        let runner = FakeSimctlRunner(results: [success, success])
        let transport = SimctlDeveloperTransport(deviceID: "ABC", runner: runner)
        let coordinate = try Coordinate(latitude: 37.7749, longitude: -122.4194)
        let setAcknowledgement = try await transport.setCoordinate(coordinate, operationID: 7)
        XCTAssertTrue(setAcknowledgement.acknowledged)
        let clearAcknowledgement = try await transport.clear()
        XCTAssertTrue(clearAcknowledgement.acknowledged)
        let recorded = await runner.recordedInvocations()
        let invocations = recorded.map(\.arguments)
        XCTAssertEqual(invocations, [
            ["location", "ABC", "set", "37.7749,-122.4194"],
            ["location", "ABC", "clear"]
        ])
    }

    func testFailedSetIsNotAcknowledged() async {
        let failure = ExternalCommandResult(exitStatus: 1, standardOutput: "", standardError: "failed")
        let transport = SimctlDeveloperTransport(deviceID: "ABC", runner: FakeSimctlRunner(results: [failure]))
        await XCTAssertAsyncThrowsError({ try await transport.setCoordinate(try Coordinate(latitude: 1, longitude: 2), operationID: 1) })
    }

    func testRejectsInvalidDeviceIDBeforeCommand() async throws {
        let runner = FakeSimctlRunner(results: [])
        let transport = SimctlDeveloperTransport(deviceID: "../bad", runner: runner)
        await XCTAssertAsyncThrowsError({ try await transport.setCoordinate(try Coordinate(latitude: 1, longitude: 2), operationID: 1) })
        let recordedInvocations = await runner.recordedInvocations()
        XCTAssertTrue(recordedInvocations.isEmpty)
    }

    func testLiveBootedSimulatorWhenRequested() async throws {
        guard let deviceID = ProcessInfo.processInfo.environment["LIVE_SIMCTL_DEVICE_ID"] else {
            throw XCTSkip("set LIVE_SIMCTL_DEVICE_ID to a booted simulator UDID")
        }
        let transport = SimctlDeveloperTransport(deviceID: deviceID, runner: ProcessExternalCommandRunner())
        let preparation = try await transport.prepare()
        XCTAssertTrue(preparation.authorizedDevice)
        let backend = DeviceServiceBackend(transport: transport, clock: ContinuousMonotonicClock())
        _ = try await backend.prepare()
        let coordinate = try Coordinate(latitude: 37.3317, longitude: -122.0302)
        let receipt = try await backend.setCoordinate(coordinate, sequence: 0)
        XCTAssertTrue(receipt.serviceAcknowledged)
        let outcome = try await backend.clear()
        XCTAssertEqual(outcome, .serviceAcknowledged)
        await backend.disconnect()
    }
}

private func XCTAssertAsyncThrowsError<T>(_ expression: () async throws -> T, file: StaticString = #filePath, line: UInt = #line) async {
    do {
        _ = try await expression()
        XCTFail("expected error", file: file, line: line)
    } catch {}
}
