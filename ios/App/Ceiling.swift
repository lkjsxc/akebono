import Foundation

/// The most the picture may take of one connection, in Mbit/s. A short round trip says that a viewer is near, not how much its Wi-Fi carries, so this
/// starts moderately, rises while the picture has use for more and nothing waits, and falls as soon as something does. Fed about once a second.
/// `chosen` is what the person set, which then simply holds; WebRTC still sends less when the line carries less. As in Ceiling.kt.
struct Ceiling {
    static let start = 12.0, most = 50.0
    private static let least = 3.0, firstHold = 8.0, starting = 5.0
    /// Quantizer of H.264 and H.265 below which more bits can hardly be seen.
    private static let fine = 24.0

    private(set) var mbps: Double
    private let chosen: Int
    private var last: Speed.Reading?
    private var quickest = Double.infinity, lastTrip = 0.0, slow = 0
    private var lost = 0, newlyLost = 0, sinceSeen = 0
    private var jammed = -9.0, hold = 0.0, began = Double.infinity
    private var retryAt = 0.0, raised = false
    private var way: String?

    init(_ chosen: Int = 0) { self.chosen = chosen; mbps = chosen > 0 ? Double(chosen) : Self.start }

    /// All packets the viewer has missed so far, by its own count.
    mutating func missed(_ total: Int) { newlyLost += max(0, total - lost); lost = total }

    /// `free` when the way is direct and costs nothing by the byte.
    mutating func next(_ now: Speed.Reading, free: Bool) -> Double {
        let previous = last.flatMap { $0.encoder == now.encoder && $0.frames <= now.frames && $0.packets <= now.packets ? $0 : nil }
        last = now
        if now.frames > 0 { began = min(began, now.atSeconds) }
        // Another way has a round trip of its own. Measured against the old one's it would seem jammed for good.
        if let next = now.way { if next != way { quickest = .infinity; slow = 0 }; way = next }
        if let trip = now.roundTripMs {
            quickest = min(quickest, trip)
            // One late answer is common on Wi-Fi. The same one is read several times, so only a new value is a second one.
            if trip <= quickest + 25 { slow = 0 } else if trip != lastTrip { slow += 1 }
            lastTrip = trip
        }
        guard chosen == 0, let before = previous else { return mbps }
        let packets = now.packets - before.packets, frames = now.frames - before.frames, seconds = now.atSeconds - before.atSeconds
        if packets <= 0 || frames <= 0 || seconds <= 0 { return mbps }
        sinceSeen += packets
        let sent = Double(now.bytes - before.bytes) * 8 / seconds / 1e6
        // WebRTC begins far too slowly and queues the first pictures itself. That says nothing of the network; round trip and loss do.
        let queued = (now.waitSeconds - before.waitSeconds) * 1000 / Double(packets) > 20
        let waits = queued && now.atSeconds > began + Self.starting || slow >= 2
        let loses = newlyLost > 20 && newlyLost > sinceSeen / 100
        if newlyLost > 0 { newlyLost = 0; sinceSeen = 0 }
        let maximum = free ? Self.most : Self.start
        if waits || loses {
            // Once for one jam, not again while it drains. A still picture sends little on any line, so that says nothing of what fits.
            let fits = now.limit == "bandwidth" ? min(mbps, sent) : mbps
            if now.atSeconds >= jammed + 2 {
                mbps = max(Self.least, fits * 0.8)
                // Back off longer only if we tried a higher rate. Otherwise a second queue during
                // the wait could keep restarting a minute's delay even at the lowest rate.
                if raised || hold == 0 {
                    hold = hold == 0 ? Self.firstHold : min(hold * 2, 64)
                    retryAt = now.atSeconds + hold
                    raised = false
                }
            }
            jammed = now.atSeconds
            retryAt = max(retryAt, jammed + Self.firstHold)
        } else if !queued, now.atSeconds >= retryAt, sent > mbps * 0.75, Double(now.qp - before.qp) / Double(frames) > Self.fine {
            if mbps < maximum { raised = true }
            mbps *= 1.15
        }
        mbps = min(mbps, maximum)
        return mbps
    }
}
