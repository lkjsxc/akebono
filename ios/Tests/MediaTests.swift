import XCTest
@testable import akebono

/// The cases of CodecsTest.kt, CeilingTest.kt and SpeedTest.kt.
final class MediaTests: XCTestCase {
    private let offer = ["v=0", "m=audio 9 UDP/TLS/RTP/SAVPF 111", "a=rtpmap:111 opus/48000/2",
        "m=video 9 UDP/TLS/RTP/SAVPF 96 97 103 104 45 107", "a=rtpmap:96 VP8/90000", "a=rtpmap:97 rtx/90000",
        "a=rtpmap:103 H264/90000", "a=rtpmap:104 rtx/90000", "a=rtpmap:45 AV1/90000", "a=rtpmap:107 H264/90000",
        "m=application 9 UDP/DTLS/SCTP webrtc-datachannel", ""].joined(separator: "\r\n")

    private func video(_ sdp: String) -> String {
        sdp.components(separatedBy: "\r\n").first { $0.hasPrefix("m=video") }!.components(separatedBy: "SAVPF ")[1]
    }

    func testHardwareComesFirst() {
        XCTAssertEqual(video(Codecs.prefer(offer, ["AV1", "H264"])), "103 107 45 96 97 104")
        let both = offer.replacingOccurrences(of: "45 AV1", with: "45 H265").replacingOccurrences(of: "107 H264", with: "107 VP9")
        XCTAssertEqual(video(Codecs.prefer(both, ["H264", "H265"])), "45 103 96 97 104 107")
        XCTAssertEqual(Codecs.prefer(offer, []), offer)
        XCTAssertEqual(Codecs.prefer(offer, ["H265"]), offer)
    }

    func testTheBestKindOfH264ComesFirst() {
        let kinds = ["1;profile-level-id=42001f", "0;profile-level-id=42001f", "1;profile-level-id=42e01f", "1;profile-level-id=4d001f", "0;profile-level-id=f4001f", "1;profile-level-id=f4001f"]
        let offer = (["m=video 9 UDP/TLS/RTP/SAVPF 96 1 2 3 4 5 6", "a=rtpmap:96 VP8/90000"] + kinds.enumerated().flatMap { i, kind in
            ["a=rtpmap:\(i + 1) H264/90000", "a=fmtp:\(i + 1) level-asymmetry-allowed=1;packetization-mode=\(kind)"]
        }).joined(separator: "\r\n")
        XCTAssertEqual(video(Codecs.prefer(offer, ["H264"])), "6 4 3 1 5 2 96")
        XCTAssertEqual(Codecs.raise("a=fmtp:1 packetization-mode=1;profile-level-id=42e01f\r\nb"), "a=fmtp:1 packetization-mode=1;profile-level-id=42e034\r\nb")
    }

    private struct Line {
        var ceiling = Ceiling(), second = 0, bytes = 0, wait = 0.0, qp = 0
        /// One second in which `mbps` left with `each` ms of waiting for a packet.
        @discardableResult mutating func go(_ mbps: Double? = nil, rtt: Double = 4, each: Double = 1, kind: Int = 30, free: Bool = true, limit: String = "bandwidth", way: String? = nil) -> Double {
            second += 1; bytes += Int((mbps ?? ceiling.mbps) * 1e6 / 8); wait += each; qp += 60 * kind
            return ceiling.next(.init(codec: "H264", encoder: "a", frames: second * 60, roundTripMs: rtt, limit: limit, bytes: bytes, packets: second * 1000,
                waitSeconds: wait, qp: qp, atSeconds: Double(second), way: way), free: free)
        }
    }

    func testTheCeilingRisesOnlyWithReason() {
        var calm = Line(), good = Line(), metered = Line(), chosen = Line(ceiling: Ceiling(8))
        for _ in 0..<30 { calm.go(); good.go(kind: 20); metered.go(free: false); chosen.go(8, rtt: 90, each: 90) }
        XCTAssertEqual([calm, good, metered, chosen].map(\.ceiling.mbps), [50, 12, 12, 8])
    }

    func testALineThatFillsUpIsRelievedAndSettles() {
        var line = Line()
        let all = (1...120).map { line.go(min(line.ceiling.mbps, 20), rtt: line.ceiling.mbps > 20 ? 60 + Double($0 % 3) : 4) }
        XCTAssertTrue(all.dropFirst(20).allSatisfy { (12...25).contains($0) }, "\(all)")
        XCTAssertLessThanOrEqual(zip(all, all.dropFirst()).count { $1 < $0 }, 4, "\(all)")
    }

    func testAnotherQueueBeforeWeTryForMoreCannotDoubleTheWait() {
        var line = Line()
        for _ in 0..<6 { line.go(3) }
        line.go(3, each: 33)
        for _ in 0..<4 { line.go(3) }
        line.go(3, each: 22.1)
        for _ in 0..<7 { XCTAssertEqual(line.go(3), 3) }
        XCTAssertEqual(line.go(3), 3.45, accuracy: 0.01)

        line.go(3, each: 33)
        for _ in 0..<4 { line.go(3) }
        line.go(3, each: 22.1)
        for _ in 0..<10 { XCTAssertEqual(line.go(3), 3) }
        XCTAssertEqual(line.go(3), 3.45, accuracy: 0.01)
    }

    func testOneJamCountsOnceAndLossCountsToo() {
        var jam = Line(), loss = Line()
        for _ in 0..<12 { jam.go(); loss.go() }
        let high = jam.ceiling.mbps
        for _ in 0..<2 { jam.go(each: 80) }
        XCTAssertEqual(jam.ceiling.mbps, high * 0.8, accuracy: 0.01)
        loss.ceiling.missed(500)
        XCTAssertLessThan(loss.go(), high)
    }

    func testWhatIsNoJam() {
        var start = Line(), late = Line()
        for each in [143.0, 236, 350, 160] { XCTAssertEqual(start.go(9, each: each), 12) }
        for _ in 0..<4 { start.go() }
        XCTAssertGreaterThan(start.ceiling.mbps, 12)
        for _ in 0..<6 { late.go(1) }
        for _ in 0..<3 { late.go(1, rtt: 80) }
        XCTAssertEqual(late.ceiling.mbps, 12)
        XCTAssertEqual(late.go(1, rtt: 90, limit: "none"), 9.6, accuracy: 0.01)
    }

    func testAnotherWayWithALongerRoundTripIsNoJam() {
        var line = Line()
        for _ in 0..<10 { line.go(way: "home") }
        // Both ends find each other through the internet instead. WebRTC starts small there, and the line then carries whatever is asked.
        for i in 0..<80 { line.go(i < 4 ? 1 : nil, rtt: 45 + Double(i % 3), way: "outside") }
        XCTAssertEqual(line.ceiling.mbps, 50)
    }

    func testSpeedCountsEveryIntervalOnItsOwn() throws {
        var speed = Speed()
        XCTAssertNil(speed.result())
        let read = { (frames: Int, seconds: Double, encoder: String, trip: Double?) in Speed.Reading(encoder: encoder, frames: frames, encodeSeconds: seconds, roundTripMs: trip) }
        speed.add(read(100, 0.5, "a", 20)); speed.add(read(100, 0.5, "a", nil)); speed.add(read(200, 1.3, "a", 30), "120/9"); speed.add(read(10, 0.2, "b", nil))
        speed.seen(["bufferMs": 3.5, "decoder": "FFmpeg <b>", "hardware": false, "frames": "many", "other": 1, "each": [[60, 17, 2], [59, 17, "x"], "y", [48, 21, 14]] as [Any]])
        let result = try XCTUnwrap(speed.result()), viewer = try XCTUnwrap(result["viewer"] as? JSON)
        XCTAssertEqual(result["encodeMs"] as? Double, 8)
        XCTAssertEqual(result["encodeWorstMs"] as? Double, 20)
        XCTAssertEqual(result["roundTripMs"] as? Double, 25)
        XCTAssertEqual(Set(viewer.keys), ["bufferMs", "decoder", "hardware"])
        XCTAssertEqual(viewer.text("decoder"), "FFmpeg b")
        XCTAssertEqual(Set(result.filter { $0.key.hasPrefix("perSecond") }.compactMap { $0.value as? String }), ["120/9/100", "60/17/2 48/21/14"])
        XCTAssertTrue(JSONSerialization.isValidJSONObject(result))
    }

    func testBarsBesideTheScreenAreCutOnlyWhenTheyMakeSense() {
        func part(_ rect: CGRect, _ scale: Double) -> CGRect? { Picture.part(rect, scale, 1206, 2622) }
        XCTAssertNil(part(CGRect(x: 0, y: 0, width: 402, height: 874), 3)) // Everywhere.
        XCTAssertEqual(part(CGRect(x: 0, y: 344, width: 402, height: 185), 3), CGRect(x: 0, y: 1032, width: 1206, height: 556))
        XCTAssertNil(part(CGRect(x: 0, y: 0, width: 402, height: 874), 1)) // A ninth of it is no screen.
        XCTAssertNil(part(CGRect(x: 0, y: 0, width: 1206, height: 2622), 3)) // Pixels already.
        XCTAssertNil(Picture.part(nil, nil, 1206, 2622))
    }
}
