import CryptoKit
import XCTest
@testable import akebono

/// The same values as in host/app/src/test and tools/relays.test.mjs: all three ends must build the same strings.
final class ProtocolTests: XCTestCase {
    private func bytes(_ hex: String) -> Data {
        let digits = Array(hex)
        return Data(stride(from: 0, to: digits.count, by: 2).map { UInt8(String(digits[$0...$0 + 1]), radix: 16)! })
    }

    func testHostIdIsWhatTheViewerComputes() { XCTAssertEqual(Protocol.hostId(Data("akebono".utf8)), "vinbrjs7bdxumwwaqqtbetmez5") }

    func testInvitationWorksOnceAndExpires() {
        let start = Date(timeIntervalSince1970: 0), soon = start + 1
        var pairing = Pairing()
        let secret = Protocol.unb64(pairing.open(start))!
        let proof = Protocol.b64(Protocol.pairProof(secret, "n", "viewer"))
        XCTAssertNil(pairing.redeem(proof, "n", "someone else", soon))
        XCTAssertNil(pairing.redeem(proof, "another nonce", "viewer", soon))
        XCTAssertEqual(pairing.room(soon)?.topic, Room.of(secret).topic)
        XCTAssertEqual(pairing.redeem(proof, "n", "viewer", soon)?.secret, Room.of(secret, "viewer").secret)
        XCTAssertNil(pairing.room(soon))
        XCTAssertNil(pairing.redeem(proof, "n", "viewer", soon))
        let late = Protocol.unb64(pairing.open(start))!
        XCTAssertNil(pairing.redeem(Protocol.b64(Protocol.pairProof(late, "n", "v")), "n", "v", start + Pairing.lifetime + 1))
    }

    func testOwnSignatureIsWhatWebCryptoReads() throws {
        let key = Protocol.b64(Identity.spki), signature = try Identity.sign("text")
        XCTAssertEqual(Protocol.unb64(signature)?.count, 64)
        XCTAssertTrue(Identity.verify(key, "text", signature))
        XCTAssertFalse(Identity.verify(key, "other", signature))
        XCTAssertFalse(Identity.verify(Protocol.b64(P256.Signing.PrivateKey().publicKey.derRepresentation), "text", signature))
        XCTAssertFalse(Identity.verify("x", "text", "y"))
    }

    /// The first vectors of BIP-340's own list.
    func testSignsAsRelaysAsk() {
        let zero = String(repeating: "0", count: 63)
        for (secret, aux, message, signature) in [
            (zero + "3", zero + "0", zero + "0",
             "e907831f80848d1069a5371b402410364bdf1c5f8307b0084c55f1ce2dca821525f66a4a85ea8b71e482a74f382d2ce5ebeee8fdb2172f477df4900d310536c0"),
            ("B7E151628AED2A6ABF7158809CF4F3C762E7160F38B4DA56A784D9045190CFEF", zero + "1", "243F6A8885A308D313198A2E03707344A4093822299F31D0082EFA98EC4E6C89",
             "6896bd60eeae296db48a229ff71dfe071bde413e6d43f917dc8dcf8c78de33418906d11ac976abccb20b091292bff4ea897efcb639ea871cfa95f6de339e4b0a"),
        ] { XCTAssertEqual(Nostr.hex(Nostr.Signer(bytes(secret)).sign(bytes(message), bytes(aux))), signature) }
    }

    func testOnlyTheSameRoomAndTopicOpenAMessage() throws {
        let link = Data(repeating: 7, count: 16), room = Room.of(link, "viewer")
        let sealed = try XCTUnwrap(room.seal(room.topic, "someone-else", [["k": "hello"], ["k": "ice"]]))
        XCTAssertEqual(room.unseal(room.topic, sealed)?.bodies.map { $0.text("k") }, ["hello", "ice"])
        XCTAssertNil(room.unseal(room.topicOf("someone-else"), sealed))
        XCTAssertNil(Room.of(link, "other").unseal(room.topic, sealed))
        XCTAssertNil(room.unseal(room.topic, sealed.dropLast(4) + "AAAA"))
        XCTAssertNil(room.unseal(room.topic, "x"))
    }

    func testNoNumberFromOutsideIsTooBig() {
        let said = try? JSONSerialization.jsonObject(with: Data(#"{"huge":1e300,"below":-1e300,"some":7.9,"yes":true,"word":"9"}"#.utf8)) as? JSON
        XCTAssertEqual(["huge", "below", "some", "yes", "word", "missing"].map { said?.whole($0, 1000) }, [1000, 0, 7, 0, 0, 0])
    }

    func testDeletingTheAppUnpairsEveryone() throws {
        let one = UUID().uuidString, two = UUID().uuidString
        defer { for name in [one, two] { UserDefaults.standard.removePersistentDomain(forName: name) } }
        let memory = try XCTUnwrap(UserDefaults(suiteName: one))
        var viewers = Viewers(memory)
        viewers.put(Viewer(key: "a", name: "A", seen: Date(), room: "r"))
        XCTAssertNotNil(Viewers(memory).find("a"))
        XCTAssertNil(Viewers(try XCTUnwrap(UserDefaults(suiteName: two))).find("a"))
        XCTAssertNil(Viewers(memory).find("a"))
    }

    func testAgreesWithTheViewer() {
        let room = Room.of(Data(0..<16), "viewer")
        XCTAssertEqual(room.topic, "03bf775994e4cd56398834170c326997045783ce7cf1cc4936f20b16eeec072b")
        let said = room.unseal(room.topic, "HxP4jAGJVtc7K20KSKV3UsjaMdeUiYxTkMhsD7mxXEGkZfj9eh8FeK889k81PgwaBUxplhZjOc5PjO21Cpq2NW483POFn4mnAaM")
        XCTAssertEqual(said?.bodies.map { $0.text("k") }, ["あ"])
    }

    func testRelayPasswordsExpire() {
        let server = OwnRelay.turn("turn:example.org:3478", "secret", Date(timeIntervalSince1970: 0), "me")
        XCTAssertEqual(server.text("username"), "43200:me")
        XCTAssertEqual(server.text("credential"), "fbSl+kb6tryJ821riAPHitPeMOo=")
        for good in ["turn:example.org:3478", "turns:example.org:443?transport=tcp", "0123456789abcdef0123456789abcdef"] { XCTAssertTrue(OwnRelay.accepts(good), good) }
        for bad in ["", "https://example.org", "example.org:3478", "turn:"] { XCTAssertFalse(OwnRelay.accepts(bad), bad) }
    }
}
