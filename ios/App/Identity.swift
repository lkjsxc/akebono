import CryptoKit
import Foundation
import Security

/// Small secrets that stay on this device: they are in no backup and move to no other one.
enum Vault {
    private static func place(_ name: String) -> [CFString: Any] {
        [kSecClass: kSecClassGenericPassword, kSecAttrService: "akebono", kSecAttrAccount: name]
    }
    static func get(_ name: String) -> Data? {
        var found: CFTypeRef?
        let query = place(name).merging([kSecReturnData: true]) { $1 }
        return SecItemCopyMatching(query as CFDictionary, &found) == errSecSuccess ? found as? Data : nil
    }
    @discardableResult static func put(_ name: String, _ data: Data) -> Bool {
        let kept: [CFString: Any] = [kSecValueData: data, kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        let changed = SecItemUpdate(place(name) as CFDictionary, kept as CFDictionary)
        return (changed == errSecItemNotFound ? SecItemAdd(place(name).merging(kept) { $1 } as CFDictionary, nil) : changed) == errSecSuccess
    }
}

/// This device's key. It is made in the Secure Enclave and cannot leave it; the simulator has none and keeps a plain one.
enum Identity {
    private enum Key { case enclave(SecureEnclave.P256.Signing.PrivateKey), plain(P256.Signing.PrivateKey) }

    private static let key: Key = {
        if SecureEnclave.isAvailable {
            if let kept = Vault.get("enclave"), let key = try? SecureEnclave.P256.Signing.PrivateKey(dataRepresentation: kept) { return .enclave(key) }
            let access = SecAccessControlCreateWithFlags(nil, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly, .privateKeyUsage, nil)
            if let access, let key = try? SecureEnclave.P256.Signing.PrivateKey(accessControl: access), Vault.put("enclave", key.dataRepresentation) { return .enclave(key) }
        }
        if let kept = Vault.get("key"), let key = try? P256.Signing.PrivateKey(rawRepresentation: kept) { return .plain(key) }
        let key = P256.Signing.PrivateKey()
        Vault.put("key", key.rawRepresentation)
        return .plain(key)
    }()

    static let spki: Data = {
        switch key { case .enclave(let k): k.publicKey.derRepresentation; case .plain(let k): k.publicKey.derRepresentation }
    }()
    static let id = Protocol.hostId(spki)

    /// As WebCrypto writes it: r and s, 32 bytes each.
    static func sign(_ text: String) throws -> String {
        let data = Data(text.utf8)
        let signature = switch key { case .enclave(let k): try k.signature(for: data); case .plain(let k): try k.signature(for: data) }
        return Protocol.b64(signature.rawRepresentation)
    }

    static func verify(_ viewerKey: String, _ text: String, _ signature: String) -> Bool {
        guard let spki = Protocol.unb64(viewerKey), let key = try? P256.Signing.PublicKey(derRepresentation: spki),
              let raw = Protocol.unb64(signature), let given = try? P256.Signing.ECDSASignature(rawRepresentation: raw) else { return false }
        return key.isValidSignature(given, for: Data(text.utf8))
    }
}

/// `room` is where it finds this device again: the secret of a `Room`.
struct Viewer: Codable, Equatable, Identifiable {
    var key: String, name: String, seen: Date, room: String
    var id: String { key }
}

/// Paired viewers. Removing one here is what revokes it.
struct Viewers {
    private(set) var all: [Viewer]

    /// iOS keeps the vault when an app is deleted, but not `memory`. Whoever deletes akebono takes it from every viewer.
    init(_ memory: UserDefaults = .standard) {
        let kept = memory.bool(forKey: "viewers") ? Vault.get("viewers") : nil
        memory.set(true, forKey: "viewers")
        all = kept.flatMap { try? JSONDecoder().decode([Viewer].self, from: $0) } ?? []
        if kept == nil { save() }
    }

    func find(_ key: String) -> Viewer? { all.first { $0.key == key } }
    mutating func put(_ viewer: Viewer) { all.removeAll { $0.key == viewer.key }; all.append(viewer); save() }
    mutating func remove(_ key: String) { all.removeAll { $0.key == key }; save() }
    private func save() { if let data = try? JSONEncoder().encode(all) { Vault.put("viewers", data) } }
}

/// One open invitation at a time: usable once, for five minutes, and only in memory.
struct Pairing {
    static let lifetime: TimeInterval = 5 * 60
    private var secret: Data?
    private var expires = Date.distantPast

    func left(_ now: Date) -> TimeInterval { secret == nil ? 0 : max(0, expires.timeIntervalSince(now)) }

    /// Where whoever holds the link meets this device.
    func room(_ now: Date) -> Room? { now <= expires ? secret.map { Room.of($0) } : nil }

    /// Gives the secret that the link carries.
    mutating func open(_ now: Date) -> String {
        let fresh = Protocol.random(16)
        secret = fresh
        expires = now + Self.lifetime
        return Protocol.b64(fresh)
    }

    /// Uses the link up, and gives the room its viewer keeps.
    mutating func redeem(_ proof: String, _ hostNonce: String, _ viewerKey: String, _ now: Date) -> Room? {
        guard let current = secret else { return nil }
        if now > expires { secret = nil; return nil }
        guard let given = Protocol.unb64(proof),
              HMAC<SHA256>.isValidAuthenticationCode(given, authenticating: Data("akebono-pair-v1\n\(hostNonce)\n\(viewerKey)".utf8), using: SymmetricKey(data: current)) else { return nil }
        secret = nil
        return Room.of(current, viewerKey)
    }
}
