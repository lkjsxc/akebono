import CryptoKit
import Foundation

/// A relay for the picture, for networks that allow no direct connection. akebono runs none: whoever wants one enters their own, either a
/// TURN address with its shared secret (relay/ in this repository, or coturn with use-auth-secret) or the ID and token of a Cloudflare
/// TURN key. The secret stays here; each connection gets a name and password that expire.
enum OwnRelay {
    /// These learn both ends' addresses, never the content.
    private static let stun: JSON = ["urls": ["stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302"]]
    private static let ttl = 12 * 3600

    static var address: String { UserDefaults.standard.string(forKey: "relay") ?? "" }
    static func set(_ address: String, _ secret: String) {
        UserDefaults.standard.set(address, forKey: "relay")
        Vault.put("relay", Data(secret.utf8))
    }

    static func accepts(_ address: String) -> Bool { isTurn(address) || isCloudflare(address) }
    private static func isTurn(_ address: String) -> Bool { address.wholeMatch(of: /turns?:[^\s\/?]+(\?transport=(udp|tcp))?/) != nil }
    private static func isCloudflare(_ address: String) -> Bool { address.wholeMatch(of: /[0-9a-f]{32}/) != nil }

    /// The scheme coturn calls use-auth-secret.
    static func turn(_ address: String, _ secret: String, _ now: Date, _ name: String) -> JSON {
        let user = "\(Int(now.timeIntervalSince1970) + ttl):\(name)"
        let password = Data(HMAC<Insecure.SHA1>.authenticationCode(for: Data(user.utf8), using: SymmetricKey(data: Data(secret.utf8))))
        return ["urls": address.contains("?") ? [address] : [address, "\(address)?transport=tcp"], "username": user, "credential": password.base64EncodedString()]
    }

    /// Gives the servers for this end and for the viewer, on the main queue. If Cloudflare does not answer, the connection is tried without a relay.
    static func servers(_ done: @escaping (_ ours: [JSON], _ theirs: [JSON]) -> Void) {
        let address = address, secret = String(decoding: Vault.get("relay") ?? Data(), as: UTF8.self)
        if isTurn(address) {
            // A relay limits what one name may use, so each end has its own.
            let own = { [stun, turn(address, secret, Date(), Nostr.hex(Protocol.random(8)))] }
            return done(own(), own())
        }
        guard isCloudflare(address) else { return done([stun], [stun]) }
        var ask = URLRequest(url: URL(string: "https://rtc.live.cloudflare.com/v1/turn/keys/\(address)/credentials/generate-ice-servers")!, timeoutInterval: 6)
        ask.httpMethod = "POST"
        ask.setValue("Bearer \(secret)", forHTTPHeaderField: "Authorization")
        ask.setValue("application/json", forHTTPHeaderField: "Content-Type")
        ask.httpBody = Data(#"{"ttl":\#(ttl)}"#.utf8)
        URLSession.shared.dataTask(with: ask) { data, _, _ in
            let said = data.flatMap { try? JSONSerialization.jsonObject(with: $0) as? JSON }?["iceServers"] as? [JSON]
            DispatchQueue.main.async { done(said ?? [stun], said ?? [stun]) }
        }.resume()
    }
}
