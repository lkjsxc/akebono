import CryptoKit
import Foundation

typealias JSON = [String: Any]

/// For tools/ios.mjs, which keeps what a debug build says. A release says nothing.
func trace(_ text: @autoclosure () -> String) {
    #if DEBUG
    FileHandle.standardError.write(Data("\(Date().formatted(.iso8601.time(includingFractionalSeconds: true))) \(text())\n".utf8))
    #endif
}

extension Dictionary where Key == String, Value == Any {
    func text(_ key: String) -> String { self[key] as? String ?? "" }
    /// A whole number from 0 to `most`, whatever a stranger wrote there: turning a number too big for Int into one ends the app.
    func whole(_ key: String, _ most: Double) -> Int { Int(Swift.min(most, Swift.max(0, number(key) ?? 0))) }
    func number(_ key: String) -> Double? {
        // A true or false is a number to Foundation, and must not count as one here.
        guard let n = self[key] as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID(), n.doubleValue.isFinite else { return nil }
        return n.doubleValue
    }
    var data: Data { (try? JSONSerialization.data(withJSONObject: self)) ?? Data() }
}

/// The strings both ends sign. Each has its own label, so one can never stand in for another. Protocol.kt and web/link.js build the same.
enum Protocol {
    static func b64(_ bytes: some DataProtocol) -> String {
        Data(bytes).base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }
    static func unb64(_ text: String) -> Data? {
        let plain = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        return Data(base64Encoded: plain + String(repeating: "=", count: (4 - plain.count % 4) % 4))
    }
    static func sha256(_ bytes: some DataProtocol) -> Data { Data(SHA256.hash(data: bytes)) }
    static func hmac(_ key: Data, _ text: String) -> Data { Data(HMAC<SHA256>.authenticationCode(for: Data(text.utf8), using: SymmetricKey(data: key))) }
    static func random(_ size: Int) -> Data {
        var system = SystemRandomNumberGenerator()
        return Data((0..<size).map { _ in UInt8.random(in: 0...255, using: &system) })
    }
    private static func digest(_ text: String) -> String { b64(sha256(Data(text.utf8))) }

    static func challenge(_ viewerNonce: String, _ hostNonce: String, _ viewerKey: String) -> String {
        "akebono-challenge-v1\n\(viewerNonce)\n\(hostNonce)\n\(viewerKey)"
    }
    static func offer(_ hostNonce: String, _ viewerNonce: String, _ hostId: String, _ sdp: String) -> String {
        "akebono-offer-v1\n\(hostNonce)\n\(viewerNonce)\n\(hostId)\n\(digest(sdp))"
    }
    static func servers(_ viewerNonce: String, _ hostNonce: String, _ viewerKey: String, _ ice: String) -> String {
        "akebono-servers-v1\n\(viewerNonce)\n\(hostNonce)\n\(viewerKey)\n\(digest(ice))"
    }
    static func answer(_ viewerNonce: String, _ hostNonce: String, _ viewerKey: String, _ sdp: String) -> String {
        "akebono-answer-v1\n\(viewerNonce)\n\(hostNonce)\n\(viewerKey)\n\(digest(sdp))"
    }
    static func pairProof(_ secret: Data, _ hostNonce: String, _ viewerKey: String) -> Data { hmac(secret, "akebono-pair-v1\n\(hostNonce)\n\(viewerKey)") }

    static func hostId(_ spki: Data) -> String {
        let alphabet = Array("abcdefghijklmnopqrstuvwxyz234567")
        var id = "", buffer = 0, count = 0
        for byte in sha256(spki) {
            buffer = buffer << 8 | Int(byte)
            count += 8
            while count >= 5, id.count < 26 { count -= 5; id.append(alphabet[buffer >> count & 31]) }
            buffer &= 1 << count - 1
        }
        return id
    }
}
