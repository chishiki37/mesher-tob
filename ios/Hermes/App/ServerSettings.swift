import Foundation
import Security

/// A Hermes machine the app knows about: one gateway / Webapp.
struct SavedMachine: Codable, Identifiable, Hashable {
    let id: UUID
    var label: String
    var url: URL
}

/// Saved machines (UserDefaults) and each one's sign-in tokens (Keychain).
enum ServerSettings {
    private static let machinesKey = "hermes.machines.v1"
    private static let service = "app.hermes.ios"

    static var machines: [SavedMachine] {
        get {
            if let d = UserDefaults.standard.data(forKey: machinesKey),
               let list = try? JSONDecoder().decode([SavedMachine].self, from: d) {
                return list
            }
            return migrateSingleServer()
        }
        set {
            UserDefaults.standard.set(try? JSONEncoder().encode(newValue), forKey: machinesKey)
        }
    }

    static func tokens(for id: UUID) -> AuthTokens? {
        guard let d = keychainData("tokens-\(id.uuidString)") else { return nil }
        return try? JSONDecoder().decode(AuthTokens.self, from: d)
    }

    static func setTokens(_ t: AuthTokens?, for id: UUID) {
        setKeychainData("tokens-\(id.uuidString)", t.flatMap { try? JSONEncoder().encode($0) })
    }

    /// Version 2 kept one server under `hermes.webappURL` + Keychain `tokens`.
    private static func migrateSingleServer() -> [SavedMachine] {
        guard let s = UserDefaults.standard.string(forKey: "hermes.webappURL"), let url = URL(string: s) else { return [] }
        let m = SavedMachine(id: UUID(), label: defaultLabel(for: url), url: url)
        if let d = keychainData("tokens") {
            setKeychainData("tokens-\(m.id.uuidString)", d)
            setKeychainData("tokens", nil)
        }
        UserDefaults.standard.removeObject(forKey: "hermes.webappURL")
        machines = [m]
        return [m]
    }

    static func defaultLabel(for url: URL) -> String {
        guard let host = url.host() else { return "Hermes" }
        if host.hasSuffix(".ts.net") { return host.split(separator: ".").first.map { String($0).capitalized } ?? host }
        return host
    }

    /// Accepts "192.168.1.5:9120", "mac.tailnet.ts.net", or a full URL.
    /// A bare host defaults to the Webapp's port, 9120; a Tailscale name to HTTPS.
    static func normalize(_ input: String) -> URL? {
        var s = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty else { return nil }
        let hadScheme = s.contains("://")
        if !hadScheme { s = "http://" + s }
        while s.hasSuffix("/") { s.removeLast() }
        guard var comps = URLComponents(string: s), let host = comps.host, !host.isEmpty else { return nil }
        if !hadScheme && host.hasSuffix(".ts.net") { comps.scheme = "https" }
        else if !hadScheme && comps.port == nil { comps.port = 9120 }
        return comps.url
    }

    private static func keychainData(_ account: String) -> Data? {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                kSecAttrService as String: service,
                                kSecAttrAccount as String: account,
                                kSecReturnData as String: true,
                                kSecMatchLimit as String: kSecMatchLimitOne]
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess else { return nil }
        return out as? Data
    }

    private static func setKeychainData(_ account: String, _ data: Data?) {
        let base: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                   kSecAttrService as String: service,
                                   kSecAttrAccount as String: account]
        SecItemDelete(base as CFDictionary)
        guard let data else { return }
        var add = base
        add[kSecValueData as String] = data
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
        SecItemAdd(add as CFDictionary, nil)
    }
}
