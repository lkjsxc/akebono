import Foundation
import WebRTC

/// What the person set for the picture. Zero means automatic.
enum Quality {
    private static func get(_ key: String, _ usual: Int) -> Int { UserDefaults.standard.object(forKey: key) == nil ? usual : UserDefaults.standard.integer(forKey: key) }
    static var mbps: Int { get { get("mbps", 0) } set { UserDefaults.standard.set(newValue, forKey: "mbps") } }
    /// The longer side in pixels.
    static var side: Int { get { get("side", 0) } set { UserDefaults.standard.set(newValue, forKey: "side") } }
    static var fps: Int { get { get("fps", 60) } set { UserDefaults.standard.set(newValue, forKey: "fps") } }
    static var h264Only: Int { get { get("h264", 0) } set { UserDefaults.standard.set(newValue, forKey: "h264") } }
    /// How long a browser keeps pictures so as to show them on their beat, in ms. Zero shows each at once.
    static var hold: Int { get { get("hold", 0) } set { UserDefaults.standard.set(newValue, forKey: "hold") } }
}

protocol SessionHost: AnyObject {
    var factory: RTCPeerConnectionFactory { get }
    var video: RTCVideoTrack { get }
    var audio: RTCAudioTrack { get }
    /// Codecs this device encodes in hardware.
    var hardware: [String] { get }
    /// Whether the network in use may cost its owner money by the byte.
    var metered: Bool { get }
    func send(_ session: Session, _ body: JSON)
    /// This viewer has proved itself: asks for the servers its connection may use, for `servers`.
    func vouch(_ session: Session)
    func redeem(_ proof: String, _ hostNonce: String, _ viewerKey: String) -> Room?
    /// Pairs, or gives a viewer already paired its new room.
    func pair(_ session: Session, _ room: Room)
    func isPaired(_ key: String) -> Bool
    /// Asks the person holding the device.
    func askToPair(_ session: Session, _ name: String, _ answer: @escaping (Bool) -> Void)
    func onLive(_ session: Session)
    /// The viewer asks how things stand.
    func onPing(_ session: Session)
    func end(_ session: Session)
}

/// One viewer. No peer connection exists, and no address of this device is sent, until the viewer has proved its key and is paired.
/// Everything runs on the main queue. `room` is where it was heard, and `owner` the only viewer that room is for, or nil for the pairing link's.
/// iOS lets no app touch or type for another, so whatever a viewer sends to that end is dropped here.
final class Session: NSObject, RTCPeerConnectionDelegate, RTCDataChannelDelegate {
    let peer: String, room: Room, owner: String?
    private unowned let host: SessionHost
    private(set) var viewerKey = "", name = "", live = false
    private(set) var speed = Speed()

    private let hostNonce = Protocol.b64(Protocol.random(16))
    private var viewerNonce = "", asked = false, ended = false, offered = false, hurried = false
    private var ice: [JSON]?, allowed: String?
    private var connection: RTCPeerConnection?, sender: RTCRtpSender?
    private var act: RTCDataChannel?
    /// Messages heard but not looked at yet.
    private let lock = NSLock()
    private var waiting = 0
    private var early: [RTCIceCandidate] = []
    private var ceiling = Ceiling(Quality.mbps), current = 0.0, since = Date()
    /// Room for the sound beside the picture, in bits a second.
    private static let sound = 1_000_000

    init(_ peer: String, _ room: Room, _ owner: String?, _ host: SessionHost) {
        self.peer = peer; self.room = room; self.owner = owner; self.host = host
    }

    func receive(_ body: JSON) {
        trace("\(peer.prefix(4)) says \(body.text("k")), ended \(ended)")
        if ended { return }
        switch body.text("k") {
        // Said again while our reply is on its way or lost.
        case "hello": if viewerKey.isEmpty || (!asked && viewerKey == body.text("key") && viewerNonce == body.text("nonce")) { challenge(body) }
        case "bye": if !live { host.end(self) }
        case "offer": if !asked { asked = true; consider(body) }
        case "ice":
            guard let c = body["c"] as? JSON, !c.text("candidate").isEmpty else { return }
            let candidate = RTCIceCandidate(sdp: c.text("candidate"), sdpMLineIndex: Int32(c.whole("sdpMLineIndex", 1000)), sdpMid: c["sdpMid"] as? String)
            // WebRTC drops an address that comes before the offer has been taken in.
            if offered { connection?.add(candidate) { _ in } } else if early.count < 64 { early.append(candidate) }
        default: break
        }
    }

    private func signed(_ text: String) -> String { (try? Identity.sign(text)) ?? "" }

    private func challenge(_ body: JSON) {
        viewerKey = body.text("key")
        viewerNonce = body.text("nonce")
        if viewerKey.isEmpty || viewerNonce.isEmpty || (owner != nil && viewerKey != owner) { return host.end(self) }
        host.send(self, ["k": "challenge", "key": Protocol.b64(Identity.spki), "nonce": hostNonce,
            "sig": signed(Protocol.challenge(viewerNonce, hostNonce, viewerKey)), "hold": Quality.hold]) // Now, because it shapes the viewer's offer.
    }

    private func consider(_ body: JSON) {
        let sdp = body.text("sdp")
        name = String(String.UnicodeScalarView(body.text("name").unicodeScalars.filter { $0.properties.generalCategory != .control }).prefix(40))
        guard !viewerKey.isEmpty, Identity.verify(viewerKey, Protocol.offer(hostNonce, viewerNonce, Identity.id, sdp), body.text("sig")) else { return refuse("proof") }
        let paired = host.isPaired(viewerKey)
        if owner != nil {
            if !paired { return refuse("unpaired") }
            host.vouch(self)
            return allow(sdp)
        }
        guard let kept = host.redeem(body.text("pair"), hostNonce, viewerKey) else { return refuse("expired") }
        host.vouch(self)
        if ended { return } // Too many are watching.
        if paired { host.pair(self, kept); return allow(sdp) }
        host.send(self, ["k": "wait"])
        host.askToPair(self, name) { [weak self] yes in
            guard let self, !self.ended else { return }
            if yes { self.host.pair(self, kept); self.allow(sdp) } else { self.refuse("declined") }
        }
    }

    func refuse(_ why: String) {
        host.send(self, ["k": "refused", "why": why])
        host.end(self)
    }

    private func allow(_ sdp: String) { allowed = sdp; begin() }

    func servers(_ ours: [JSON], _ theirs: [JSON]) {
        if ice != nil || ended { return }
        ice = ours
        let text = String(decoding: (try? JSONSerialization.data(withJSONObject: theirs)) ?? Data("[]".utf8), as: UTF8.self)
        host.send(self, ["k": "servers", "ice": text, "sig": signed(Protocol.servers(viewerNonce, hostNonce, viewerKey, text))])
        begin()
    }

    /// Once both the person's answer and the servers are here, in either order.
    private func begin() {
        guard let ice, let sdp = allowed, !ended, connection == nil else { return }
        let config = RTCConfiguration()
        config.iceServers = ice.map { entry in
            let urls = entry["urls"] as? [String] ?? [entry.text("urls")]
            return RTCIceServer(urlStrings: urls, username: entry["username"] as? String, credential: entry["credential"] as? String)
        }
        config.sdpSemantics = .unifiedPlan
        config.bundlePolicy = .maxBundle
        config.continualGatheringPolicy = .gatherContinually
        let none = RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil)
        guard let pc = host.factory.peerConnection(with: config, constraints: none, delegate: self) else { return refuse("failed") }
        connection = pc
        let hardware = Quality.h264Only == 1 ? host.hardware.filter { $0 != "H265" } : host.hardware
        let offer = RTCSessionDescription(type: .offer, sdp: Codecs.raise(Codecs.prefer(sdp, hardware)))
        pc.setRemoteDescription(offer) { [weak self] error in self?.go(error) { me in
            me.sender = pc.add(me.host.video, streamIds: ["akebono"])
            pc.add(me.host.audio, streamIds: ["akebono"])
            me.prefer(.maintainFramerate)
            me.limit(me.ceiling.mbps)
            me.offered = true
            for candidate in me.early { pc.add(candidate) { _ in } }
            me.early = []
            pc.answer(for: none) { answer, error in me.go(error) { me in
                guard let answer else { return me.refuse("failed") }
                pc.setLocalDescription(answer) { error in me.go(error) { me in
                    me.host.send(me, ["k": "answer", "sdp": answer.sdp, "sig": me.signed(Protocol.answer(me.viewerNonce, me.hostNonce, me.viewerKey, answer.sdp))])
                } }
            } }
        } }
    }

    /// The next step on the main queue, or the end of the session on failure.
    private func go(_ error: Error?, _ step: @escaping (Session) -> Void) {
        DispatchQueue.main.async { trace("step \(String(describing: error))"); if self.ended { return }; if error == nil { step(self) } else { self.refuse("failed") } }
    }

    // The connection's own news, on its thread.

    func peerConnection(_ pc: RTCPeerConnection, didGenerate c: RTCIceCandidate) {
        DispatchQueue.main.async {
            if !self.ended { self.host.send(self, ["k": "ice", "c": ["candidate": c.sdp, "sdpMid": c.sdpMid ?? "", "sdpMLineIndex": Int(c.sdpMLineIndex)] as JSON]) }
        }
    }
    func peerConnection(_ pc: RTCPeerConnection, didChange state: RTCPeerConnectionState) {
        DispatchQueue.main.async {
            trace("connection \(state.rawValue)")
            if state == .connected, !self.live, !self.ended { self.live = true; self.since = Date(); self.host.onLive(self) }
            if state == .failed || state == .closed { self.host.end(self) }
        }
    }
    func peerConnection(_ pc: RTCPeerConnection, didOpen channel: RTCDataChannel) {
        guard channel.label == "act" else { return }
        channel.delegate = self
        DispatchQueue.main.async { if !self.ended, self.act == nil { self.act = channel; if self.live { self.host.onLive(self) } } }
    }
    func peerConnection(_ pc: RTCPeerConnection, didChange state: RTCSignalingState) {}
    func peerConnection(_ pc: RTCPeerConnection, didAdd stream: RTCMediaStream) {}
    func peerConnection(_ pc: RTCPeerConnection, didRemove stream: RTCMediaStream) {}
    func peerConnectionShouldNegotiate(_ pc: RTCPeerConnection) {}
    func peerConnection(_ pc: RTCPeerConnection, didChange state: RTCIceConnectionState) {}
    func peerConnection(_ pc: RTCPeerConnection, didChange state: RTCIceGatheringState) {}
    func peerConnection(_ pc: RTCPeerConnection, didRemove candidates: [RTCIceCandidate]) {}

    // A page that closes or reloads says so here at once; the connection itself would seem alive for another 15 seconds.
    func dataChannelDidChangeState(_ channel: RTCDataChannel) {
        if channel.readyState == .closed { DispatchQueue.main.async { if self.act === channel, !self.ended { self.host.end(self) } } }
    }
    func dataChannel(_ channel: RTCDataChannel, didReceiveMessageWith buffer: RTCDataBuffer) {
        // Everything else a viewer sends is touch and typing, which stops here.
        guard buffer.data.count < 20_000, let message = try? JSONSerialization.jsonObject(with: buffer.data) as? JSON, ["seen", "ping"].contains(message.text("k")) else { return }
        // The rest of a flood is lost, so that ending this session never waits long behind it.
        if !lock.withLock({ waiting < 100 ? { waiting += 1; return true }() : false }) { return }
        DispatchQueue.main.async {
            self.lock.withLock { self.waiting -= 1 }
            if !self.live { return }
            if message.text("k") == "ping" { return self.host.onPing(self) }
            self.speed.seen(message)
            self.ceiling.missed(message.whole("lost", 1e12))
        }
    }

    // Bitrate.

    /// `captured` is how the pictures came from the screen in the last second.
    func measure(_ captured: Pace.Sample? = nil, past: [Int] = []) {
        connection?.statistics { report in
            guard let now = Speed.Reading(report) else { return }
            DispatchQueue.main.async {
                if !self.live { return }
                self.speed.add(now, captured)
                self.hurry(now)
                let next = self.ceiling.next(now, free: !self.host.metered && !now.relayed)
                if abs(next - self.current) > 0.1 { self.limit(next) }
                if var flow = self.speed.flow {
                    flow["most"] = Quality.fps
                    flow["past"] = past
                    self.tell(flow)
                }
            }
        }
    }

    /// Uses the settings as they are now.
    func tune() { ceiling = Ceiling(Quality.mbps); limit(ceiling.mbps) }

    private func prefer(_ way: RTCDegradationPreference) {
        guard let sender else { return }
        let parameters = sender.parameters
        parameters.degradationPreference = NSNumber(value: way.rawValue)
        sender.parameters = parameters
    }

    private func limit(_ mbps: Double) {
        current = mbps
        let bits = Int(mbps * 1e6)
        if let sender {
            let parameters = sender.parameters
            for encoding in parameters.encodings { encoding.maxBitrateBps = NSNumber(value: bits); encoding.maxFramerate = NSNumber(value: Quality.fps) }
            sender.parameters = parameters
        }
        connection?.setBweMinBitrateBps(nil, currentBitrateBps: nil, maxBitrateBps: NSNumber(value: bits + Self.sound))
    }

    /// WebRTC begins with a small, coarse picture and takes 20 seconds to find out what a home network carries. A viewer this near gets the full
    /// picture at once. For a far one the same start would fill the line's buffer. As in Session.kt.
    private func hurry(_ now: Speed.Reading) {
        guard !hurried, !host.metered, !now.relayed, let trip = now.roundTripMs, trip <= 10, (0.6...5).contains(Date().timeIntervalSince(since)) else { return }
        hurried = true
        let bits = Int(ceiling.mbps * 1e6)
        connection?.setBweMinBitrateBps(nil, currentBitrateBps: NSNumber(value: min(bits, 25_000_000)), maxBitrateBps: NSNumber(value: bits + Self.sound))
        // The picture was made small for the slow beginning and would grow in steps. A change of this forgets that.
        prefer(.maintainFramerateAndResolution)
        prefer(.maintainFramerate)
    }

    func tell(_ message: JSON) {
        if let act, act.readyState == .open { act.sendData(RTCDataBuffer(data: message.data, isBinary: false)) }
    }

    func close() {
        ended = true
        live = false
        act?.delegate = nil
        act = nil
        sender = nil
        connection?.delegate = nil
        connection?.close()
        connection = nil
    }
    /// From here on nothing this viewer has sent, or still sends, has any effect.
    func end() { ended = true; live = false }
}

extension Speed.Reading {
    init?(_ report: RTCStatisticsReport) {
        let rows = report.statistics
        guard let video = rows.values.first(where: { $0.type == "outbound-rtp" && $0.values["kind"] as? String == "video" })?.values else { return nil }
        func number(_ key: String) -> Double { (video[key] as? NSNumber)?.doubleValue ?? 0 }
        func row(_ id: NSObject?) -> [String: NSObject]? { (id as? String).flatMap { rows[$0]?.values } }
        let way = rows.values.first { $0.type == "transport" }?.values["selectedCandidatePairId"]
        let pair = row(way)
        let kinds = ["localCandidateId", "remoteCandidateId"].map { row(pair?[$0])?["candidateType"] as? String }
        let codec = row(video["codecId"])
        let format = codec?["sdpFmtpLine"] as? String ?? ""
        self.init(codec: (codec?["mimeType"] as? String)?.components(separatedBy: "/").last ?? "", encoder: video["encoderImplementation"] as? String ?? "",
            hardware: (video["powerEfficientEncoder"] as? NSNumber)?.boolValue, width: Int(number("frameWidth")), height: Int(number("frameHeight")),
            frames: Int(number("framesEncoded")), encodeSeconds: number("totalEncodeTime"), perSecond: number("framesPerSecond"),
            roundTripMs: (pair?["currentRoundTripTime"] as? NSNumber).map { $0.doubleValue * 1000 }, relayed: kinds.contains("relay"),
            kind: format.firstMatch(of: /profile-level-id=(\w+)/).map { String($0.1) }, limit: video["qualityLimitationReason"] as? String,
            bytes: Int(number("bytesSent")), packets: Int(number("packetsSent")), waitSeconds: number("totalPacketSendDelay"), qp: Int(number("qpSum")),
            atSeconds: report.timestamp_us / 1e6, way: way as? String)
    }
}
