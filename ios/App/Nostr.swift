import Foundation

/// The one kind of event sent through Nostr relays, signed as they ask (NIP-01, BIP-340).
enum Nostr {
    /// Of the "ephemeral" kinds, which relays pass on and need not store.
    static let kind = 26712

    static func hex(_ bytes: some Sequence<UInt8>) -> String { bytes.map { String(format: "%02x", $0) }.joined() }

    /// The key lives as long as this object and protects nothing: what the two ends believe is signed and sealed elsewhere.
    /// So this need not hide its timing.
    struct Signer {
        private let d: U256
        private let key: Data

        init(_ secret: Data = Protocol.random(32)) {
            let d0 = U256(secret).reduced(U256.n), (x, y) = Curve.times(d0)
            d = y.odd ? U256.n.minus(d0) : d0
            key = x.bytes
        }

        func event(_ topic: String, _ content: String, at: Int) -> String {
            // Topic and content are hex and base64url, so nothing in them needs escaping.
            let tags = "[[\"x\",\"\(topic)\"]]"
            let id = Protocol.sha256(Data("[0,\"\(hex(key))\",\(at),\(kind),\(tags),\"\(content)\"]".utf8))
            return "[\"EVENT\",{\"id\":\"\(hex(id))\",\"pubkey\":\"\(hex(key))\",\"created_at\":\(at),\"kind\":\(kind),\"tags\":\(tags),\"content\":\"\(content)\",\"sig\":\"\(hex(sign(id)))\"}]"
        }

        func sign(_ message: Data, _ aux: Data = Protocol.random(32)) -> Data {
            let mask = Self.tagged("BIP0340/aux", aux), t = Data(zip(d.bytes, mask).map { $0 ^ $1 })
            let k0 = U256(Self.tagged("BIP0340/nonce", t, key, message)).reduced(U256.n), (x, y) = Curve.times(k0)
            let k = y.odd ? U256.n.minus(k0) : k0
            let e = U256(Self.tagged("BIP0340/challenge", x.bytes, key, message)).reduced(U256.n)
            return x.bytes + k.plus(e.times(d, U256.n), U256.n).bytes
        }

        private static func tagged(_ tag: String, _ parts: Data...) -> Data {
            let t = Protocol.sha256(Data(tag.utf8))
            return Protocol.sha256(parts.reduce(t + t, +))
        }
    }
}

/// Just enough arithmetic for one signature now and then: plain rather than fast, some milliseconds each.
struct U256: Equatable {
    var high: UInt128, low: UInt128
    static let zero = U256(high: 0, low: 0), one = U256(high: 0, low: 1)
    /// The curve's field, and the order of its base point.
    static let p = U256(high: .max, low: 0xfffffffffffffffffffffffefffffc2f)
    static let n = U256(high: 0xfffffffffffffffffffffffffffffffe, low: 0xbaaedce6af48a03bbfd25e8cd0364141)

    init(high: UInt128, low: UInt128) { self.high = high; self.low = low }
    init(_ bytes: Data) {
        let half = { (part: Data) in part.reduce(UInt128(0)) { $0 << 8 | UInt128($1) } }
        self.init(high: half(bytes.prefix(16)), low: half(bytes.suffix(16)))
    }
    var bytes: Data { Data([high, low].flatMap { half in (0..<16).map { UInt8(truncatingIfNeeded: half >> (120 - 8 * $0)) } }) }
    var odd: Bool { low & 1 == 1 }
    func bit(_ i: Int) -> Bool { (i < 128 ? low >> i : high >> (i - 128)) & 1 == 1 }

    private func atLeast(_ m: U256) -> Bool { high > m.high || (high == m.high && low >= m.low) }
    /// Wraps around, which is right where a carry was lost.
    func minus(_ b: U256) -> U256 {
        let (l, borrow) = low.subtractingReportingOverflow(b.low)
        return U256(high: high &- b.high &- (borrow ? 1 : 0), low: l)
    }
    func reduced(_ m: U256) -> U256 { atLeast(m) ? minus(m) : self }

    // Everything below takes and gives numbers smaller than m.
    func plus(_ b: U256, _ m: U256 = p) -> U256 {
        let (l, carry) = low.addingReportingOverflow(b.low)
        let (h, over) = high.addingReportingOverflow(b.high)
        let (top, more) = h.addingReportingOverflow(carry ? 1 : 0)
        let sum = U256(high: top, low: l)
        return over || more || sum.atLeast(m) ? sum.minus(m) : sum
    }
    func less(_ b: U256, _ m: U256 = p) -> U256 { atLeast(b) ? minus(b) : plus(m.minus(b), m) }
    func times(_ b: U256, _ m: U256 = p) -> U256 {
        var r = U256.zero
        for i in stride(from: 255, through: 0, by: -1) { r = r.plus(r, m); if b.bit(i) { r = r.plus(self, m) } }
        return r
    }
    /// By Fermat: to the power of p - 2.
    var inverse: U256 {
        let e = U256.p.minus(U256(high: 0, low: 2))
        var r = U256.one
        for i in stride(from: 255, through: 0, by: -1) { r = r.times(r); if e.bit(i) { r = r.times(self) } }
        return r
    }
}

enum Curve {
    private static let gx = U256(high: 0x79be667ef9dcbbac55a06295ce870b07, low: 0x029bfcdb2dce28d959f2815b16f81798)
    private static let gy = U256(high: 0x483ada7726a3c4655da4fbfc0e1108a8, low: 0xfd17b448a68554199c47d08ffb10d4b8)

    /// k times the curve's base point, in Jacobian coordinates until the end.
    static func times(_ k: U256) -> (U256, U256) {
        var x = U256.zero, y = U256.one, z = U256.zero // Nothing yet.
        for i in stride(from: 255, through: 0, by: -1) {
            if z != .zero {
                let a = x.times(x), b = y.times(y), c = b.times(b), xb = x.times(b)
                let d = xb.plus(xb).plus(xb.plus(xb)), e = a.plus(a).plus(a), c4 = c.plus(c).plus(c.plus(c))
                let x2 = e.times(e).less(d.plus(d))
                z = y.plus(y).times(z)
                y = e.times(d.less(x2)).less(c4.plus(c4))
                x = x2
            }
            guard k.bit(i) else { continue }
            if z == .zero { x = gx; y = gy; z = .one; continue }
            let zz = z.times(z), h = gx.times(zz).less(x), r = gy.times(zz).times(z).less(y)
            let hh = h.times(h), v = x.times(hh), hhh = h.times(hh)
            let x2 = r.times(r).less(hhh).less(v.plus(v))
            y = r.times(v.less(x2)).less(y.times(hhh))
            x = x2
            z = z.times(h)
        }
        let w = z.inverse, ww = w.times(w)
        return (x.times(ww), y.times(ww).times(w))
    }
}
