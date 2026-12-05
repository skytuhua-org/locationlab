import Foundation
import Security

struct HostRelaySettings: Equatable, Sendable {
    var host: String
    var port: String
    var token: String
}

/// Stores non-secret connection settings in user defaults and the operator token in Keychain.
enum HostRelaySettingsStore {
    private static let hostKey = "hostRelay.host"
    private static let portKey = "hostRelay.port"
    private static let service = "org.skytuhua.locationlab.host-relay"
    private static let account = "operator-token"

    static func load() -> HostRelaySettings {
        HostRelaySettings(
            host: UserDefaults.standard.string(forKey: hostKey) ?? "",
            port: UserDefaults.standard.string(forKey: portKey) ?? "",
            token: loadToken() ?? ""
        )
    }

    static func save(_ settings: HostRelaySettings) {
        UserDefaults.standard.set(settings.host, forKey: hostKey)
        UserDefaults.standard.set(settings.port, forKey: portKey)
        _ = saveToken(settings.token)
    }

    static func saveProvisioning(token: String, port: UInt16) -> Bool {
        guard port != 0, saveToken(token) else { return false }
        UserDefaults.standard.set("", forKey: hostKey)
        UserDefaults.standard.set(String(port), forKey: portKey)
        return true
    }

    private static var baseQuery: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account
        ]
    }

    @discardableResult
    private static func saveToken(_ token: String) -> Bool {
        let data = Data(token.utf8)
        let attributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        ]
        let updateStatus = SecItemUpdate(baseQuery as CFDictionary, attributes as CFDictionary)
        guard updateStatus == errSecItemNotFound else { return updateStatus == errSecSuccess }
        var query = baseQuery
        query[kSecValueData as String] = data
        query[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(query as CFDictionary, nil) == errSecSuccess
    }

    private static func loadToken() -> String? {
        var query = baseQuery
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data,
              let token = String(data: data, encoding: .utf8) else { return nil }
        return token
    }
}
