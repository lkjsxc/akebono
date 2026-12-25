import CryptoKit
import Foundation
import zlib

/// Where this device and one viewer, or whoever holds the pairing link, leave each other messages. The secret gives the topics their
/// names and seals what is said there, so a relay learns neither who meets nor what they say. It opens no session: keys do that.
struct Room {
    struct Said { let peer: String, bodies: [JSON] }

    let secret: Data
    /// Where this device listens.
    let topic: String
    private let key: SymmetricKey
    private static let most = 64 << 10

    init(_ secret: Data) {
        self.secret = secret
        key = SymmetricKey(data: Protocol.hmac(secret, "akebono-seal-v1"))
        topic = Self.topic(secret, "host")
    }

    /// The link's own room, or with a viewer's key the one that viewer keeps after pairing.
    static func of(_ link: Data, _ viewerKey: String = "") -> Room { Room(Protocol.hmac(link, "akebono-room-v1\n\(viewerKey)")) }

    private static func topic(_ secret: Data, _ peer: String) -> String { Nostr.hex(Protocol.hmac(secret, "akebono-topic-v1\n\(peer)")) }
    func topicOf(_ peer: String) -> String { Self.topic(secret, peer) }

    func seal(_ topic: String, _ peer: String, _ bodies: [JSON]) -> String? {
        let plain = [UInt8](JSON(dictionaryLiteral: ("p", peer), ("b", bodies)).data)
        var size = compressBound(uLong(plain.count))
        var small = [UInt8](repeating: 0, count: Int(size))
        guard compress(&small, &size, plain, uLong(plain.count)) == Z_OK,
              let box = try? AES.GCM.seal(small.prefix(Int(size)), using: key, authenticating: Data(topic.utf8)) else { return nil }
        return box.combined.map { Protocol.b64($0) } // Twelve bytes of nonce, the text, the tag.
    }

    /// Nil for anything the other end did not say.
    func unseal(_ topic: String, _ content: String) -> Said? {
        guard let bytes = Protocol.unb64(content), let box = try? AES.GCM.SealedBox(combined: bytes),
              let small = try? AES.GCM.open(box, using: key, authenticating: Data(topic.utf8)) else { return nil }
        var size = uLong(Self.most)
        var plain = [UInt8](repeating: 0, count: Self.most)
        guard uncompress(&plain, &size, [UInt8](small), uLong(small.count)) == Z_OK,
              let said = try? JSONSerialization.jsonObject(with: Data(plain.prefix(Int(size)))) as? JSON,
              let bodies = said["b"] as? [JSON], (8...32).contains(said.text("p").count) else { return nil }
        return Said(peer: said.text("p"), bodies: bodies)
    }
}
