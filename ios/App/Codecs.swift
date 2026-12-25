import Foundation

/// Which codec carries the picture. The sender uses the first one in the viewer's offer that both ends know, and browsers offer VP8 first,
/// which an iPhone encodes only in software. So the offer is reordered here. As in Codecs.kt.
enum Codecs {
    private static let order = ["H265", "H264", "AV1", "VP9", "VP8"]
    /// The kinds of H.264, best first, as the first four digits of profile-level-id.
    private static let profiles = ["640c", "6400", "f400", "4d00", "42e0", "4200"]

    /// The offer with what this device encodes in `hardware` first. Everything else keeps its place behind, as the fallback.
    static func prefer(_ offer: String, _ hardware: [String]) -> String {
        let first = order.filter(hardware.contains)
        var lines = offer.components(separatedBy: "\r\n")
        guard let at = lines.firstIndex(where: { $0.hasPrefix("m=video ") }), !first.isEmpty else { return offer }
        let part = lines[(at + 1)...].prefix { !$0.hasPrefix("m=") }
        func table(_ start: String) -> [String: String] {
            Dictionary(part.filter { $0.hasPrefix(start) }.compactMap { line in
                let pair = line.dropFirst(start.count).split(separator: " ", maxSplits: 1).map(String.init)
                return pair.count == 2 ? (pair[0], pair[1]) : nil
            }) { $1 }
        }
        let names = table("a=rtpmap:").mapValues { $0.components(separatedBy: "/")[0].uppercased() }
        let settings = table("a=fmtp:").mapValues { $0.lowercased() }
        func rank(_ type: String) -> [Int] {
            let codec = names[type].flatMap(first.firstIndex(of:)) ?? first.count
            guard names[type] == "H264", first.contains("H264") else { return [codec, 0] }
            guard let text = settings[type] else { return [codec, profiles.count] }
            // Without packetization-mode=1 every picture has to be cut into slices as small as a packet.
            let split = text.contains("packetization-mode=1") ? 0 : profiles.count
            let kind = text.components(separatedBy: "profile-level-id=").dropFirst().first.map { String($0.prefix(4)) }
            return [codec, split + (kind.flatMap(profiles.firstIndex(of:)) ?? profiles.count)]
        }
        let words = lines[at].components(separatedBy: " ")
        let types = words.dropFirst(3).enumerated().sorted { a, b in
            let (x, y) = (rank(a.element), rank(b.element))
            return x == y ? a.offset < b.offset : x.lexicographicallyPrecedes(y)
        }.map(\.element)
        lines[at] = (words.prefix(3) + types).joined(separator: " ")
        return lines.joined(separator: "\r\n")
    }

    /// Browsers name level 3.1 for H.264 and decode far more. Apple's encoder takes the level at its word: 3.1 means 7 pictures a second at the size
    /// of an iPhone's screen. So this end reads it as 5.2.
    static func raise(_ offer: String) -> String { offer.replacing(/(profile-level-id=[0-9a-fA-F]{4})[0-9a-fA-F]{2}/) { "\($0.1)34" } }
}
