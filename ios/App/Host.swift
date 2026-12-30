import Network
import SwiftUI
import UserNotifications
import WebRTC

/// Stays reachable, holds the shared screen, and runs the sessions. All on the main queue. As HostService.kt.
/// iOS lets this app run in the background only while it shares the screen. Otherwise it can be reached only while it is open.
final class Host: ObservableObject, SessionHost {
    /// Viewers at once, and as many again that have not proved themselves yet.
    private static let most = 8

    @Published private(set) var running = false
    @Published private(set) var reachable = false
    @Published private(set) var sharing = false
    /// Waiting for the system picker, the stream or its first picture.
    @Published private(set) var starting = false
    @Published private(set) var broadcastExtensionID: String?
    @Published private(set) var problem: String?
    @Published private(set) var connected: [Viewer] = []
    @Published private(set) var asking: String?
    @Published private(set) var viewers = Viewers()

    private var relays: Relays?
    private var pairing = Pairing()
    private var sessions: [Session] = []
    /// Where this device listens, by topic: for each viewer, and for whoever holds the link.
    private var rooms: [String: (Room, String?)] = [:]
    private var outbox: [ObjectIdentifier: [JSON]] = [:]
    /// Sessions that are over. A relay, or anyone who listens there, can repeat their greeting.
    private var over: [String] = []
    private var question: (session: Session, answer: (Bool) -> Void)?
    private var screen: Screen?
    private var listening: Timer?, measuring: Timer?
    private var history = Pace.History()
    private var path: NWPathMonitor?
    private(set) var metered = false

    private let sound = Sound()
    private(set) lazy var factory: RTCPeerConnectionFactory = {
        // The first: a screen that sends no pictures leaves only the sound's small allowance, which WebRTC would take for the whole link. The second
        // tells the viewer to show each picture the moment it is decoded. Both as measured for Android, see HostService.kt.
        RTCPeerConnectionFactory.configureFieldTrials("WebRTC-Bwe-ProbingConfiguration/skip_if_est_larger_than_fraction_of_max:1.0/WebRTC-ForceSendPlayoutDelay/min_ms:0,max_ms:0/")
        return RTCPeerConnectionFactory(encoderFactory: RTCDefaultVideoEncoderFactory(), decoderFactory: RTCDefaultVideoDecoderFactory(), audioDevice: sound)
    }()
    private lazy var source = factory.videoSource(forScreenCast: false)
    private(set) lazy var video = factory.videoTrack(with: source, trackId: "screen")
    private(set) lazy var audio: RTCAudioTrack = {
        let plain = ["googEchoCancellation", "googAutoGainControl", "googNoiseSuppression", "googHighpassFilter"].reduce(into: [String: String]()) { $0[$1] = "false" }
        return factory.audioTrack(with: factory.audioSource(with: RTCMediaConstraints(mandatoryConstraints: plain, optionalConstraints: nil)), trackId: "sound")
    }()
    let hardware = ["H265", "H264"].filter { name in RTCDefaultVideoEncoderFactory.supportedCodecs().contains { $0.name == name } }

    init() {
        #if DEBUG
        // For tools/ios.mjs: on, sharing the made-up screen, with a link in the file it names.
        if let file = ProcessInfo.processInfo.environment["AKEBONO_MADE_UP"] {
            turnOn()
            share()
            DispatchQueue.main.asyncAfter(deadline: .now() + 2) { try? Data(self.link().utf8).write(to: URL(filePath: file)) }
            return
        }
        #endif
        if UserDefaults.standard.bool(forKey: "on") { turnOn() }
    }

    func turnOn() {
        if running { return }
        UserDefaults.standard.set(true, forKey: "on")
        running = true
        let relays = Relays()
        relays.onReachable = { [weak self] in self?.reachable = $0 }
        relays.onSealed = { [weak self] in self?.hear($0, $1) }
        self.relays = relays
        listen()
        relays.fill()
        let path = NWPathMonitor()
        path.pathUpdateHandler = { [weak self] now in
            guard let self, self.running else { return }
            self.metered = now.isExpensive
            if now.status == .satisfied { self.relays?.hurry() }
        }
        path.start(queue: .main)
        self.path = path
        measuring = .scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            guard let self else { return }
            let captured = self.screen?.pace.take()
            self.history.record(captured?.count ?? 0)
            for session in self.sessions where session.live { session.measure(captured, past: self.history.past) }
        }
    }

    func turnOff() {
        UserDefaults.standard.set(false, forKey: "on")
        for session in sessions { end(session) }
        stopSharing()
        listening?.invalidate(); measuring?.invalidate()
        history = Pace.History()
        path?.cancel(); path = nil
        // What was said last may still be on its way.
        if let relays { DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { relays.close() } }
        relays = nil
        pairing = Pairing()
        running = false; reachable = false; problem = nil
    }

    /// iOS lets this app run again.
    func awake() { relays?.hurry(); viewersMayHaveChanged() }
    private func viewersMayHaveChanged() { listen(); UNUserNotificationCenter.current().removeAllDeliveredNotifications() }

    // The screen.

    func share() {
        if starting || sharing { return }
        starting = true
        problem = nil
        screen?.stop()
        let screen = makeScreen(source, sound)
        self.screen = screen
        screen.onChange = { [weak self] in self?.tellAll() }
        // present() takes no window or scene. Record the state at the tap, before system UI can change it.
        let foreground = UIApplication.shared.connectedScenes.contains { $0.activationState == .foregroundActive }
        screen.start { [weak self, weak screen] result in
            guard let self, let screen, self.screen === screen else { return }
            switch result {
            case .offerBroadcast(let id):
                self.broadcastExtensionID = id
                return
            case .started: self.sharing = true
            case .ended(let failure):
                let message = failure.error.map { t(self.sharing ? "share_ended" : "share_failed", $0.localizedDescription) } ?? t("share_none")
                var record = failure.measurement(info: Bundle.main.infoDictionary ?? [:])
                record["foreground"] = foreground
                record["message"] = message
                Speed.captureFailure = record
                self.screen = nil
                self.sharing = false
                self.problem = message
            }
            self.broadcastExtensionID = nil
            self.starting = false
            self.refresh()
            guard self.sharing else { return }
            screen.again() // Whoever is here already gets what came before this.
            // For the question of a new viewer while another app is in front.
            UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
        }
    }

    func stopSharing() {
        screen?.stop()
        screen = nil
        sharing = false
        broadcastExtensionID = nil
        starting = false
        refresh()
    }

    // Finding each other.

    /// What the QR code holds.
    func link() -> String {
        defer { listen() }
        return "\(Self.page)#\(Identity.id).\(pairing.open(Date()))"
    }
    private static let page: String = {
        #if DEBUG
        if let own = ProcessInfo.processInfo.environment["AKEBONO_PAGE"] { return own }
        #endif
        return "https://lkjsxc.github.io/akebono/"
    }()

    /// Follows the paired viewers, the link that is out, and links used by sessions that still need them.
    private func listen() {
        listening?.invalidate()
        let now = Date()
        var all: [(Room, String?)] = viewers.all.compactMap { v in Protocol.unb64(v.room).map { (Room($0), v.key) } }
        all += sessions.map { ($0.room, $0.owner) }
        if let open = pairing.room(now) { all.append((open, nil)) }
        rooms = Dictionary(all.map { ($0.0.topic, $0) }) { $1 }
        relays?.listen(rooms.keys.sorted())
        let left = pairing.left(now)
        if left > 0 { listening = .scheduledTimer(withTimeInterval: left + 0.1, repeats: false) { [weak self] _ in self?.listen() } }
    }

    private func hear(_ topic: String, _ content: String) {
        trace("heard on \(topic.prefix(6)), known \(rooms[topic] != nil), opens \(rooms[topic]?.0.unseal(topic, content) != nil)")
        guard let (room, owner) = rooms[topic], let said = room.unseal(topic, content),
              let session = sessions.first(where: { $0.peer == said.peer }) ?? arrive(said, room, owner), session.room.topic == topic else { return }
        for body in said.bodies where sessions.contains(where: { $0 === session }) { session.receive(body) }
    }

    private func arrive(_ said: Room.Said, _ room: Room, _ owner: String?) -> Session? {
        if over.contains(said.peer) || said.bodies.first?.text("k") != "hello" { return nil }
        if owner == nil, pairing.left(Date()) == 0 { return nil }
        // Whoever has not proved anything yet makes room for the next.
        let waiting = sessions.filter { !$0.live && question?.session !== $0 }
        if waiting.count >= Self.most { end(waiting[0]) }
        let session = Session(said.peer, room, owner, self)
        sessions.append(session)
        expire(session)
        return session
    }

    private func expire(_ session: Session) {
        DispatchQueue.main.asyncAfter(deadline: .now() + 45) { [weak self, weak session] in
            guard let self, let session, !session.live, self.sessions.contains(where: { $0 === session }) else { return }
            if self.question?.session === session { self.expire(session) } else { self.end(session) }
        }
    }

    // What the sessions ask for.

    func send(_ session: Session, _ body: JSON) {
        trace("say \(body.text("k")) \(body.text("why"))")
        let id = ObjectIdentifier(session)
        if outbox[id] == nil {
            outbox[id] = []
            // Addresses are found in bursts; one message carries a burst.
            DispatchQueue.main.asyncAfter(deadline: .now() + (body.text("k") == "ice" ? 0.06 : 0)) { self.flush(session) }
        }
        outbox[id]?.append(body)
    }

    private func flush(_ session: Session) {
        guard let bodies = outbox.removeValue(forKey: ObjectIdentifier(session)) else { return }
        let topic = session.room.topicOf(session.peer)
        if let sealed = session.room.seal(topic, session.peer, bodies) { relays?.publish(topic, sealed) }
    }

    func vouch(_ session: Session) {
        let live = sessions.filter(\.live)
        // A page that was closed or reloaded can seem live for a while. It never keeps the same browser out.
        if live.count >= Self.most {
            guard let old = live.first(where: { $0.viewerKey == session.viewerKey }) else { return session.refuse("busy") }
            end(old)
        }
        OwnRelay.servers { ours, theirs in session.servers(ours, theirs) }
    }

    func isPaired(_ key: String) -> Bool { viewers.find(key) != nil }
    func redeem(_ proof: String, _ hostNonce: String, _ viewerKey: String) -> Room? { pairing.redeem(proof, hostNonce, viewerKey, Date()) }

    func pair(_ session: Session, _ room: Room) {
        viewers.put(Viewer(key: session.viewerKey, name: session.name, seen: Date(), room: Protocol.b64(room.secret)))
        listen()
    }

    func remove(_ viewer: Viewer) {
        viewers.remove(viewer.key)
        for session in sessions where session.viewerKey == viewer.key { session.refuse("unpaired") }
        listen()
    }

    func askToPair(_ session: Session, _ name: String, _ answer: @escaping (Bool) -> Void) {
        question?.answer(false)
        question = (session, answer)
        asking = name.isEmpty ? t("unnamed") : name
        #if DEBUG
        if ProcessInfo.processInfo.environment["AKEBONO_ALLOW"] != nil { return self.answer(true) }
        #endif
        if UIApplication.shared.applicationState == .active { return }
        // Allowing is possible only in akebono itself.
        let note = UNMutableNotificationContent()
        note.title = t("ask_title", asking!)
        note.body = t("ask_note")
        note.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "ask", content: note, trigger: nil))
    }

    func answer(_ allow: Bool) {
        guard let (_, reply) = question else { return }
        question = nil
        asking = nil
        reply(allow)
    }

    func onLive(_ session: Session) {
        guard sessions.contains(where: { $0 === session }), var viewer = viewers.find(session.viewerKey) else { return end(session) }
        viewer.name = session.name
        viewer.seen = Date()
        viewers.put(viewer)
        refresh()
        screen?.again()
        // Beside another viewer the new encoder may start just after that picture.
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { self.screen?.again() }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.7) { if session.live { session.measure() } }
    }

    func onPing(_ session: Session) { session.tell(state) }

    func end(_ session: Session) {
        session.end()
        guard let at = sessions.firstIndex(where: { $0 === session }) else { return }
        flush(session)
        sessions.remove(at: at)
        over.append(session.peer)
        if over.count > 256 { over.removeFirst() }
        keepSpeed(session)
        if question?.session === session { question = nil; asking = nil }
        // Not from inside one of the connection's own callbacks.
        DispatchQueue.main.async { session.close() }
        listen()
        refresh()
    }

    /// The settings changed. `again` for what is agreed on at the start: the viewer comes back by itself.
    func tune(again: Bool) {
        objectWillChange.send()
        for session in sessions where session.live { if again { end(session) } else { session.tune() } }
    }

    private func keepSpeed(_ session: Session) {
        guard var result = session.speed.result() else { return }
        result["at"] = Int(Date().timeIntervalSince1970 * 1000)
        result["name"] = session.name
        // What the person chose: "limitedBy" says "bandwidth" for a low bitrate of their own too.
        result["settings"] = "mbps \(Quality.mbps), side \(Quality.side), fps \(Quality.fps), h264 only \(Quality.h264Only), wait \(Quality.hold)"
        result["screen"] = screen?.about
        Speed.keep(result)
    }

    private func refresh() {
        let live = sessions.filter(\.live)
        screen?.active = !live.isEmpty
        connected = live.map { s in Viewer(key: s.viewerKey, name: s.name.isEmpty ? t("unnamed") : s.name, seen: Date(), room: "") }
        // The screen must not go dark while someone waits for it here; while another app is in front, iOS decides.
        UIApplication.shared.isIdleTimerDisabled = sharing && !live.isEmpty
        tellAll()
    }

    /// `watch`: this device can be seen but never touched from afar.
    private var state: JSON {
        let size = screen?.size ?? .zero
        return ["k": "state", "sharing": sharing, "control": false, "typing": false, "own": false, "watch": true, "name": UIDevice.current.name,
            "relays": Relays.known, "w": Int(size.width), "h": Int(size.height)]
    }
    private func tellAll() { for session in sessions where session.live { session.tell(state) } }
}

func t(_ key: String, _ values: CVarArg...) -> String {
    String(format: NSLocalizedString(key, comment: ""), locale: .current, arguments: values)
}
