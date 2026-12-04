import Foundation
import LocationContracts

public struct ExternalCommandResult: Equatable, Sendable {
    public let exitStatus: Int32
    public let standardOutput: String
    public let standardError: String

    public init(exitStatus: Int32, standardOutput: String, standardError: String) {
        self.exitStatus = exitStatus
        self.standardOutput = standardOutput
        self.standardError = standardError
    }
}

public protocol ExternalCommandRunning: Sendable {
    func run(arguments: [String]) async throws -> ExternalCommandResult
}

/// Host-side Apple simulator location transport for development validation only.
/// It cannot provide physical-device evidence and is unavailable inside an iOS app process.
public struct SimctlDeveloperTransport: DeveloperTransport {
    private let deviceID: String
    private let runner: any ExternalCommandRunning

    public init(deviceID: String, runner: any ExternalCommandRunning) {
        self.deviceID = deviceID
        self.runner = runner
    }

    public func prepare() async throws -> DeviceTransportPreparation {
        let result = try await run(["list", "devices", "-j"])
        guard result.exitStatus == 0, simulatorIsBooted(result.standardOutput) else {
            throw RuntimeError.backendUnavailable
        }
        return DeviceTransportPreparation(authorizedDevice: true, locationServiceAvailable: true)
    }

    public func setCoordinate(_ coordinate: Coordinate, operationID: UInt64) async throws -> DeviceTransportAcknowledgement {
        let location = "\(coordinate.latitude),\(coordinate.longitude)"
        let result = try await run(["location", deviceID, "set", location])
        guard result.exitStatus == 0 else { throw RuntimeError.backendUnavailable }
        return DeviceTransportAcknowledgement(acknowledged: true)
    }

    public func clear() async throws -> DeviceTransportAcknowledgement {
        let result = try await run(["location", deviceID, "clear"])
        guard result.exitStatus == 0 else { throw RuntimeError.backendUnavailable }
        return DeviceTransportAcknowledgement(acknowledged: true)
    }

    public func close() async {}

    private func run(_ arguments: [String]) async throws -> ExternalCommandResult {
        guard deviceID.count <= 128, deviceID.allSatisfy({ $0.isHexDigit || $0 == "-" }) else {
            throw RuntimeError.backendUnavailable
        }
        return try await runner.run(arguments: arguments)
    }

    private func simulatorIsBooted(_ output: String) -> Bool {
        guard let data = output.data(using: .utf8),
              let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let runtimes = root["devices"] as? [String: Any] else { return false }
        for runtime in runtimes.values {
            guard let devices = runtime as? [[String: Any]] else { continue }
            for device in devices where device["udid"] as? String == deviceID {
                return device["state"] as? String == "Booted" && device["isAvailable"] as? Bool != false
            }
        }
        return false
    }
}

#if os(macOS)
public struct ProcessExternalCommandRunner: ExternalCommandRunning {
    private let executablePath: String
    private let fixedArguments: [String]

    public init(executablePath: String = "/usr/bin/xcrun", fixedArguments: [String] = ["simctl"]) {
        self.executablePath = executablePath
        self.fixedArguments = fixedArguments
    }

    public func run(arguments: [String]) async throws -> ExternalCommandResult {
        let process = Process()
        let output = Pipe()
        let error = Pipe()
        process.executableURL = URL(fileURLWithPath: executablePath)
        process.arguments = fixedArguments + arguments
        process.standardOutput = output
        process.standardError = error
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                process.terminationHandler = { terminated in
                    let out = String(data: output.fileHandleForReading.readDataToEndOfFile(), encoding: .utf8) ?? ""
                    let err = String(data: error.fileHandleForReading.readDataToEndOfFile(), encoding: .utf8) ?? ""
                    continuation.resume(returning: ExternalCommandResult(exitStatus: terminated.terminationStatus, standardOutput: out, standardError: err))
                }
                let watchdog = Task {
                    try? await Task.sleep(nanoseconds: 2_500_000_000)
                    if process.isRunning { process.terminate() }
                }
                if Task.isCancelled {
                    watchdog.cancel()
                    continuation.resume(throwing: CancellationError())
                    return
                }
                do {
                    try process.run()
                } catch {
                    watchdog.cancel()
                    continuation.resume(throwing: RuntimeError.backendUnavailable)
                }
            }
        } onCancel: {
            if process.isRunning { process.terminate() }
        }
    }
}
#endif
