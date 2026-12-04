import Foundation
import LocationContracts

/// Host-side command-line transport for authorized physical-device validation.
/// The helper executable remains external because physical pairing material and approved
/// native binary provenance are operator-controlled. `service-acknowledged` is accepted
/// only when the helper explicitly proves a service response; process completion is not enough.
public struct IdeviceCommandLineTransport: DeveloperTransport {
    private let deviceIP: String
    private let pairingFilePath: String
    private let runner: any ExternalCommandRunning

    public init(deviceIP: String, pairingFilePath: String, runner: any ExternalCommandRunning) {
        self.deviceIP = deviceIP
        self.pairingFilePath = pairingFilePath
        self.runner = runner
    }

    public func prepare() async throws -> DeviceTransportPreparation {
        let result = try await run(["prepare", deviceIP, pairingFilePath])
        guard result.exitStatus == 0 else { throw RuntimeError.backendUnavailable }
        return DeviceTransportPreparation(authorizedDevice: true, locationServiceAvailable: true)
    }

    public func setCoordinate(_ coordinate: Coordinate, operationID: UInt64) async throws -> DeviceTransportAcknowledgement {
        let location = "\(coordinate.latitude),\(coordinate.longitude)"
        let result = try await run(["set", deviceIP, pairingFilePath, location])
        guard result.exitStatus == 0 else { throw RuntimeError.backendUnavailable }
        return DeviceTransportAcknowledgement(acknowledged: serviceAcknowledged(result))
    }

    public func clear() async throws -> DeviceTransportAcknowledgement {
        let result = try await run(["clear", deviceIP, pairingFilePath])
        guard result.exitStatus == 0 else { throw RuntimeError.backendUnavailable }
        return DeviceTransportAcknowledgement(acknowledged: serviceAcknowledged(result))
    }

    public func close() async {}

    private func run(_ arguments: [String]) async throws -> ExternalCommandResult {
        guard validDeviceIP(deviceIP), validPairingPath(pairingFilePath) else {
            throw RuntimeError.backendUnavailable
        }
        return try await runner.run(arguments: arguments)
    }

    private func validDeviceIP(_ value: String) -> Bool {
        !value.isEmpty && value.count <= 128 && value.allSatisfy { character in
            character.isLetter || character.isNumber || character == "." || character == ":" || character == "-"
        }
    }

    private func validPairingPath(_ value: String) -> Bool {
        !value.isEmpty && value.count <= 1024 && value.allSatisfy { !$0.isNewline && $0 != "\0" }
    }

    private func serviceAcknowledged(_ result: ExternalCommandResult) -> Bool {
        result.standardOutput.split(separator: "\n").contains("service-acknowledged")
    }
}
