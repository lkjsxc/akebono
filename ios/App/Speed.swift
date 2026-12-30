import Foundation

/// How fast one connection was, by this device's own clock. Only the current interval (flow) goes to the viewer. As in Speed.kt.
struct Speed {
    /// Totals and current values, as WebRTC counts them.
    struct Reading {
        var codec = "", encoder = "", hardware: Bool?, width = 0, height = 0
        var frames = 0, encodeSeconds = 0.0, perSecond = 0.0, roundTripMs: Double?, relayed = false
        /// H.264's kind as negotiated, and what WebRTC says holds the picture back.
        var kind: String?, limit: String?
        var bytes = 0, packets = 0, waitSeconds = 0.0, qp = 0, atSeconds = 0.0
        /// Which pair of addresses carries it.
        var way: String?
    }

    private var last: Reading?
    private var width = 0, height = 0, index = 0
    private(set) var flow: JSON?
    private var encode: [Double] = [], roundTrip: [Double] = [], rate: [Double] = [], wait: [Double] = [], qp: [Double] = []
    private var perSecond = 0.0
    private var viewer: JSON?
    /// Second by second, the last two minutes: from the screen and sent, and shown by the viewer.
    private var seconds: [String] = [], shown: [String] = []

    private static func keep(_ one: String, in list: inout [String]) { list.append(one); if list.count > 120 { list.removeFirst() } }

    /// What the viewer measured on its side. It comes from outside, so only these numbers and short words are kept.
    mutating func seen(_ said: JSON) {
        var kept = JSON()
        for key in ["frames", "dropped", "freezes", "lost", "bufferMs", "decodeMs", "perSecond", "hardware", "keys", "back", "delayMs"] {
            if let n = said[key] as? NSNumber, n.doubleValue.isFinite { kept[key] = n }
        }
        let decoder = String(said.text("decoder").filter { $0.isLetter || $0.isNumber || " .()-_".contains($0) }.prefix(60))
        if !decoder.isEmpty { kept["decoder"] = decoder }
        viewer = kept
        // Decoder cadence first, then the optional interval counters from web/timing.js.
        for row in (said["each"] as? [Any] ?? []).prefix(10) {
            guard let row = row as? [Any], row.count >= 3 else { continue }
            let numbers = (0..<10).map { i -> String in
                guard i < row.count, let n = row[i] as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID(),
                      (0...1e9).contains(n.doubleValue) else { return "-" }
                return String(Int(n.doubleValue.rounded()))
            }
            if !numbers.prefix(3).contains("-") { Self.keep(numbers.joined(separator: "/"), in: &shown) }
        }
    }

    /// As in Speed.kt, one row for the local record and only the counts and delays needed by web/flow.js for the viewer.
    mutating func add(_ next: Reading, _ captured: Pace.Sample? = nil) {
        // A changed encoder starts its own totals.
        let before = last.flatMap { $0.encoder == next.encoder && $0.frames <= next.frames ? $0 : nil }
        let frames = next.frames - (before?.frames ?? 0)
        let sized = next.width > 0 && next.height > 0
        if sized { width = next.width; height = next.height } // WebRTC may omit both on a still screen.
        flow = nil
        let encoded = (next.encodeSeconds - (before?.encodeSeconds ?? 0)) * 1000
        if frames > 0 { encode.append(encoded / Double(frames)) }
        if let before {
            let time = next.atSeconds - before.atSeconds
            let packets = next.packets - before.packets
            if frames > 0, time > 0 { rate.append(Double(next.bytes - before.bytes) * 8 / time / 1e6) }
            if frames > 0 { qp.append(Double(next.qp - before.qp) / Double(frames)) }
            if packets > 0 { wait.append((next.waitSeconds - before.waitSeconds) * 1000 / Double(packets)) }
            if let captured {
                index += 1
                var one: JSON = ["k": "flow", "index": index, "screen": captured.count, "sent": frames]
                one["limit"] = next.limit
                let encodeMs = frames > 0 ? encode.last.map(Self.tenth) : nil
                let waitMs = packets > 0 ? wait.last.map(Self.tenth) : nil
                one["encodeMs"] = encodeMs
                one["waitMs"] = waitMs
                flow = one
                // ScreenCaptureKit has no Android texture hold or paint fence to time.
                let size = sized ? "\(next.width)x\(next.height)" : "-"
                let first = [index, Int((time * 1000).rounded()), captured.count, captured.gapMs, captured.sourceGapMs, captured.ageMs]
                let rest = ["-", "-", String(captured.repeats), String(captured.selected), String(frames),
                    encodeMs.map { String($0) } ?? "-", waitMs.map { String($0) } ?? "-", size]
                Self.keep((first.map(String.init) + rest).joined(separator: "/"), in: &seconds)
            }
        }
        if let trip = next.roundTripMs { roundTrip.append(trip) }
        perSecond = max(perSecond, next.perSecond)
        last = next
    }

    private static func tenth(_ value: Double) -> Double { (value * 10).rounded() / 10 }

    /// Nil until a picture was sent. Times are the median and the worst of the readings.
    func result() -> JSON? {
        guard let end = last, !encode.isEmpty else { return nil }
        func middle(_ values: [Double]) -> Double? {
            let all = values.sorted()
            return all.isEmpty ? nil : Self.tenth((all[(all.count - 1) / 2] + all[all.count / 2]) / 2)
        }
        let row: [String: Any?] = [
            "codec": end.codec, "encoder": end.encoder, "hardware": end.hardware, "width": width, "height": height,
            "framesPerSecond": Int(perSecond.rounded()), "encodeMs": middle(encode), "encodeWorstMs": Self.tenth(encode.max() ?? 0),
            "roundTripMs": middle(roundTrip), "relayed": end.relayed, "kind": end.kind, "limitedBy": end.limit,
            "mbps": middle(rate), "sendWaitMs": middle(wait), "qp": middle(qp), "viewer": viewer,
            "perSecond: index/ms/callbacks/max gap ms/max source gap ms/age ms/max held ms/max paint ms/repeats/selected/encoded/encode ms/send wait ms/size": seconds.joined(separator: " "),
            "perSecond at the viewer: decoded/mean gap ms/spread ms/latest index/ms/all packets/video received/presented/freezes/dropped": shown.joined(separator: " "),
        ]
        return row.compactMapValues { $0 }
    }

    static var captureFailure: JSON? {
        get { UserDefaults.standard.dictionary(forKey: "captureFailure") }
        set { UserDefaults.standard.set(newValue, forKey: "captureFailure") }
    }

    static var captureAttempts: [JSON] {
        get { UserDefaults.standard.array(forKey: "captureAttempts") as? [JSON] ?? [] }
        set { UserDefaults.standard.set(newValue, forKey: "captureAttempts") }
    }

    // What the last connections measured, newest first.
    static var kept: [JSON] {
        UserDefaults.standard.data(forKey: "speed").flatMap { try? JSONSerialization.jsonObject(with: $0) as? [JSON] } ?? []
    }
    static func keep(_ one: JSON) {
        UserDefaults.standard.set(try? JSONSerialization.data(withJSONObject: Array(([one] + kept).prefix(20))), forKey: "speed")
    }
}

/// How the pictures come from the screen, second by second. Counted on the capture queue, read on the main one.
final class Pace: @unchecked Sendable {
    struct Sample: Equatable {
        var count = 0, gapMs = 0, sourceGapMs = 0, ageMs = 0, repeats = 0, selected = 0
    }

    private let lock = NSLock()
    private var last: Double?, stamp: Double?
    private var interval = Sample()

    private func ms(_ elapsed: Double) -> Int { Int((elapsed * 1000).rounded()) }

    /// The capture callback and the picture it delivers have separate clocks. Keep the previous pair across readings.
    func one(_ seconds: Double, selected: Bool, now: Double = ProcessInfo.processInfo.systemUptime) {
        lock.withLock {
            if let last { interval.gapMs = max(interval.gapMs, ms(now - last)) }
            if let stamp {
                interval.sourceGapMs = max(interval.sourceGapMs, ms(seconds - stamp))
                if seconds == stamp { interval.repeats += 1 }
            }
            interval.count += 1
            if selected { interval.selected += 1 }
            last = now
            stamp = seconds
        }
    }

    func take(now: Double = ProcessInfo.processInfo.systemUptime) -> Sample {
        lock.withLock {
            defer { interval = Sample() }
            if let last { interval.ageMs = max(0, ms(now - last)) }
            return interval
        }
    }

    /// A reconnecting viewer can tell whether the device kept running during a gap. Count suspended seconds as empty.
    struct History {
        private var last: ContinuousClock.Instant?
        private(set) var past: [Int] = []

        mutating func record(_ count: Int, now: ContinuousClock.Instant = .now) {
            if let last {
                let missed = min(20, max(0, Int(last.duration(to: now).components.seconds) - 1))
                past.append(contentsOf: repeatElement(0, count: missed))
            }
            last = now
            past.append(count)
            if past.count > 20 { past.removeFirst(past.count - 20) }
        }
    }
}
