import Foundation

struct HostRelayProvision: Codable, Equatable, Sendable {
    let token: String
    let port: Int
}

enum HostRelayProvisioningError: Error, Equatable {
    case invalidFile
    case persistenceFailed
    case removalFailed
}

enum HostRelayProvisioning {
    static let fileName = "relay-provision.json"
    private static let maximumBytes = 4_096

    @discardableResult
    static func consume(
        in directory: URL,
        persist: (HostRelayProvision) -> Bool,
        fileManager: FileManager = .default
    ) throws -> Bool {
        let fileURL = directory.appendingPathComponent(fileName, isDirectory: false)
        guard fileManager.fileExists(atPath: fileURL.path) else { return false }

        let provision: HostRelayProvision
        do {
            let values = try fileURL.resourceValues(forKeys: [.fileSizeKey])
            guard let fileSize = values.fileSize, fileSize <= maximumBytes else {
                throw HostRelayProvisioningError.invalidFile
            }
            let data = try Data(contentsOf: fileURL)
            let decoded = try JSONDecoder().decode(HostRelayProvision.self, from: data)
            guard (1...256).contains(decoded.token.count),
                  !decoded.token.contains("\n"),
                  !decoded.token.contains("\r"),
                  (1...65_535).contains(decoded.port) else {
                throw HostRelayProvisioningError.invalidFile
            }
            provision = decoded
        } catch {
            try? fileManager.removeItem(at: fileURL)
            throw HostRelayProvisioningError.invalidFile
        }

        guard persist(provision) else { throw HostRelayProvisioningError.persistenceFailed }
        do {
            try fileManager.removeItem(at: fileURL)
        } catch {
            throw HostRelayProvisioningError.removalFailed
        }
        return true
    }
}
