import Foundation

/// How fast one connection was, by this device's own clock. It is kept on the device and sent nowhere. As in Speed.kt.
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
        // Each is pictures, mean and spread of the time between them.
        for row in (said["each"] as? [Any] ?? []).prefix(10) {
            guard let row = row as? [Any], row.count >= 3 else { continue }
            let numbers = row.prefix(3).compactMap { ($0 as? NSNumber)?.doubleValue }.filter { abs($0) < 1e9 }
            if numbers.count == 3 { Self.keep(numbers.map { String(Int($0.rounded())) }.joined(separator: "/"), in: &shown) }
        }
    }

    /// `captured` is how the pictures came from the screen since the last time: how many, and the longest gap in ms.
    mutating func add(_ next: Reading, _ captured: String = "") {
        // A changed encoder starts its own totals.
        let before = last.flatMap { $0.encoder == next.encoder && $0.frames <= next.frames ? $0 : nil }
        let frames = next.frames - (before?.frames ?? 0)
        if frames > 0 { encode.append((next.encodeSeconds - (before?.encodeSeconds ?? 0)) * 1000 / Double(frames)) }
        if let before {
            if !captured.isEmpty { Self.keep("\(captured)/\(frames)", in: &seconds) }
            let time = next.atSeconds - before.atSeconds
            if frames > 0, time > 0 { rate.append(Double(next.bytes - before.bytes) * 8 / time / 1e6) }
            if frames > 0 { qp.append(Double(next.qp - before.qp) / Double(frames)) }
            if next.packets > before.packets { wait.append((next.waitSeconds - before.waitSeconds) * 1000 / Double(next.packets - before.packets)) }
        }
        if let trip = next.roundTripMs { roundTrip.append(trip) }
        perSecond = max(perSecond, next.perSecond)
        last = next
    }

    /// Nil until a picture was sent. Times are the median and the worst of the readings.
    func result() -> JSON? {
        guard let end = last, !encode.isEmpty else { return nil }
        func tenth(_ value: Double) -> Double { (value * 10).rounded() / 10 }
        func middle(_ values: [Double]) -> Double? {
            let all = values.sorted()
            return all.isEmpty ? nil : tenth((all[(all.count - 1) / 2] + all[all.count / 2]) / 2)
        }
        let row: [String: Any?] = [
            "codec": end.codec, "encoder": end.encoder, "hardware": end.hardware, "width": end.width, "height": end.height,
            "framesPerSecond": Int(perSecond.rounded()), "encodeMs": middle(encode), "encodeWorstMs": tenth(encode.max() ?? 0),
            "roundTripMs": middle(roundTrip), "relayed": end.relayed, "kind": end.kind, "limitedBy": end.limit,
            "mbps": middle(rate), "sendWaitMs": middle(wait), "qp": middle(qp), "viewer": viewer,
            "perSecond: pictures from the screen/longest gap ms/pictures encoded": seconds.joined(separator: " "),
            "perSecond at the viewer: pictures shown/mean gap ms/spread of the gaps ms": shown.joined(separator: " "),
        ]
        return row.compactMapValues { $0 }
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
    private let lock = NSLock()
    private var count = 0, last = 0.0, longest = 0.0

    func one(_ seconds: Double) {
        lock.withLock { count += 1; if last > 0 { longest = max(longest, seconds - last) }; last = seconds }
    }
    func take() -> String { lock.withLock { defer { count = 0; longest = 0 }; return "\(count)/\(Int((longest * 1000).rounded()))" } }
}
