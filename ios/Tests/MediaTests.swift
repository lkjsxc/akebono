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
        speed.add(read(100, 0.5, "a", 20)); speed.add(read(100, 0.5, "a", nil)); speed.add(read(200, 1.3, "a", 30)); speed.add(read(10, 0.2, "b", nil))
        speed.seen(["bufferMs": 3.5, "decoder": "FFmpeg <b>", "hardware": false, "frames": "many", "other": 1])
        let result = try XCTUnwrap(speed.result()), viewer = try XCTUnwrap(result["viewer"] as? JSON)
        XCTAssertEqual(result["encodeMs"] as? Double, 8)
        XCTAssertEqual(result["encodeWorstMs"] as? Double, 20)
        XCTAssertEqual(result["roundTripMs"] as? Double, 25)
        XCTAssertEqual(Set(viewer.keys), ["bufferMs", "decoder", "hardware"])
        XCTAssertEqual(viewer.text("decoder"), "FFmpeg b")
        XCTAssertTrue(JSONSerialization.isValidJSONObject(result))
    }

    func testRepeatedPictureKeepsTheCaptureClock() {
        for delay in [0.040, 0.060] {
            let picture = PictureTime(captured: 0.5, arrived: 0.5 + delay)
            let repeatTime = picture.repeated(at: picture.arrived + 0.005)
            XCTAssertEqual(repeatTime, 0.505, accuracy: 1e-9)
            XCTAssertLessThan(repeatTime, 31.0 / 60)
        }
    }

    func testLastFastPictureGetsAnotherChanceAfterTheFrameLimit() throws {
        let previous = PictureTime(captured: 40.0 / 60, arrived: 0.7)
        let last = PictureTime(captured: 41.0 / 60, arrived: 0.72)
        let delay = try XCTUnwrap(last.retryDelay(after: previous, fps: 30))
        XCTAssertGreaterThan(last.repeated(at: last.arrived + delay), previous.captured + 1.0 / 30)
        XCTAssertNil(last.retryDelay(after: nil, fps: 30))
        XCTAssertNil(last.retryDelay(after: previous, fps: 120))
    }

    func testCaptureAndSourceGapsSpanReadings() {
        let pace = Pace()
        pace.one(10, selected: false, now: 1)
        XCTAssertEqual(pace.take(now: 1.002), .init(count: 1, ageMs: 2))
        pace.one(10.017, selected: true, now: 1.025)
        pace.one(10.017, selected: true, now: 1.040)
        XCTAssertEqual(pace.take(now: 1.046), .init(count: 2, gapMs: 25, sourceGapMs: 17, ageMs: 6, repeats: 1, selected: 2))
        XCTAssertEqual(pace.take(now: 2.046), .init(ageMs: 1006))
    }

    func testHistoryCoversGapsAcrossConnections() {
        var history = Pace.History()
        let start = ContinuousClock.now
        history.record(60, now: start)
        history.record(55, now: start + .seconds(3))
        XCTAssertEqual(history.past, [60, 0, 0, 55])
        history.record(12, now: start + .seconds(300))
        XCTAssertEqual(history.past, Array(repeating: 0, count: 19) + [12])
    }

    func testEverySecondIsKeptOnBothSides() throws {
        var speed = Speed()
        speed.add(.init(width: 720, height: 1600, frames: 100, encodeSeconds: 0.5))
        speed.add(.init(width: 720, height: 1600, frames: 160, encodeSeconds: 0.8, atSeconds: 1),
            .init(count: 120, gapMs: 9, sourceGapMs: 8, ageMs: 5, selected: 60))
        speed.add(.init(width: 720, height: 1600, frames: 219, encodeSeconds: 1.1, atSeconds: 2.02),
            .init(count: 118, gapMs: 25, sourceGapMs: 17, ageMs: 1, repeats: 1, selected: 59))
        speed.seen(["each": [[60,17,2,1,1005,235,61,60,0,1], [59,17,"x"], "y", [48,21,14], [false,1,2], [42,23,4,-1,1e200]] as [Any]])
        let result = try XCTUnwrap(speed.result())
        XCTAssertEqual(Set(result.filter { $0.key.hasPrefix("perSecond") }.compactMap { $0.value as? String }), [
            "1/1000/120/9/8/5/-/-/0/60/60/5.0/-/720x1600 2/1020/118/25/17/1/-/-/1/59/59/5.1/-/720x1600",
            "60/17/2/1/1005/235/61/60/0/1 48/21/14/-/-/-/-/-/-/- 42/23/4/-/-/-/-/-/-/-"])
        XCTAssertTrue(JSONSerialization.isValidJSONObject(result))
    }

    func testFlowUsesOnlyTheLastIntervalAndKeepsSizeThroughIdleReadings() throws {
        var speed = Speed()
        let sample = Pace.Sample(count: 58)
        speed.add(.init(width: 720, height: 1600, frames: 100, encodeSeconds: 0.5, packets: 30, waitSeconds: 1), sample)
        XCTAssertNil(speed.flow)
        var reading = Speed.Reading(width: 1600, height: 720, frames: 140, encodeSeconds: 0.9, limit: "cpu", packets: 130, waitSeconds: 1.25)
        speed.add(reading, sample)
        let flow = try XCTUnwrap(speed.flow)
        XCTAssertEqual(flow.text("k"), "flow")
        XCTAssertEqual(flow.text("limit"), "cpu")
        XCTAssertEqual(flow.number("index"), 1)
        XCTAssertEqual(flow.number("sent"), 40)
        XCTAssertEqual(flow.number("screen"), 58)
        XCTAssertEqual(flow.number("encodeMs"), 10)
        XCTAssertEqual(flow.number("waitMs"), 2.5)
        XCTAssertTrue(JSONSerialization.isValidJSONObject(flow))
        reading.width = 0
        speed.add(reading, .init())
        XCTAssertNil(speed.flow?["encodeMs"])
        XCTAssertNil(speed.flow?["waitMs"])
        XCTAssertEqual(speed.flow?.number("sent"), 0)
        let result = try XCTUnwrap(speed.result())
        XCTAssertEqual(result.number("width"), 1600)
        XCTAssertEqual(result.number("height"), 720)
        speed.add(.init(encoder: "new", frames: 1), sample)
        XCTAssertNil(speed.flow)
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
