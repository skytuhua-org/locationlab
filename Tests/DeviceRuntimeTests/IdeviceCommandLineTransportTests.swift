import XCTest
import LocationContracts
@testable import DeviceRuntime

private actor FakeExternalRunner: ExternalCommandRunning {
    private var invocations: [[String]] = []
    private var results: [ExternalCommandResult]
    init(results: [ExternalCommandResult]) { self.results = results }
    func run(arguments: [String]) async throws -> ExternalCommandResult {
        invocations.append(arguments)
        guard !results.isEmpty else { throw RuntimeError.backendUnavailable }
        return results.removeFirst()
    }
    func recordedInvocations() -> [[String]] { invocations }
}

final class IdeviceCommandLineTransportTests: XCTestCase {
    func testPrepareUsesDeviceAndPairingArguments() async throws {
        let runner = FakeExternalRunner(results: [ExternalCommandResult(exitStatus: 0, standardOutput: "ready", standardError: "")])
        let transport = IdeviceCommandLineTransport(deviceIP: "192.0.2.10", pairingFilePath: "/local/pairing.plist", runner: runner)
        let preparation = try await transport.prepare()
        XCTAssertTrue(preparation.authorizedDevice)
        let prepareInvocations = await runner.recordedInvocations()
        XCTAssertEqual(prepareInvocations, [["prepare", "192.0.2.10", "/local/pairing.plist"]])
    }

    func testSetAndClearUseExactCommands() async throws {
        let acknowledged = ExternalCommandResult(exitStatus: 0, standardOutput: "service-acknowledged", standardError: "")
        let runner = FakeExternalRunner(results: [acknowledged, acknowledged])
        let transport = IdeviceCommandLineTransport(deviceIP: "192.0.2.10", pairingFilePath: "/local/pairing.plist", runner: runner)
        let coordinate = try Coordinate(latitude: 37.3317, longitude: -122.0302)
        let setResult = try await transport.setCoordinate(coordinate, operationID: 3)
        let clearResult = try await transport.clear()
        XCTAssertTrue(setResult.acknowledged)
        XCTAssertTrue(clearResult.acknowledged)
        let commandInvocations = await runner.recordedInvocations()
        XCTAssertEqual(commandInvocations, [
            ["set", "192.0.2.10", "/local/pairing.plist", "37.3317,-122.0302"],
            ["clear", "192.0.2.10", "/local/pairing.plist"]
        ])
    }

    func testSuccessfulTransportWithoutProofIsNotAcknowledged() async throws {
        let complete = ExternalCommandResult(exitStatus: 0, standardOutput: "transport-complete", standardError: "")
        let transport = IdeviceCommandLineTransport(deviceIP: "192.0.2.10", pairingFilePath: "/local/pairing.plist", runner: FakeExternalRunner(results: [complete]))
        let result = try await transport.setCoordinate(try Coordinate(latitude: 1, longitude: 2), operationID: 1)
        XCTAssertFalse(result.acknowledged)
    }

    func testFailureThrows() async {
        let failure = ExternalCommandResult(exitStatus: 1, standardOutput: "", standardError: "pairing failed")
        let transport = IdeviceCommandLineTransport(deviceIP: "192.0.2.10", pairingFilePath: "/local/pairing.plist", runner: FakeExternalRunner(results: [failure]))
        await XCTAssertIdeviceThrows({ try await transport.prepare() })
    }
}

private func XCTAssertIdeviceThrows<T>(_ expression: () async throws -> T, file: StaticString = #filePath, line: UInt = #line) async {
    do {
        _ = try await expression()
        XCTFail("expected error", file: file, line: line)
    } catch {}
}
