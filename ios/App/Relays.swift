import Foundation

/// Keeps this device reachable without a server of our own, through a few public Nostr relays; web/relays.js is the other end.
/// They pass on short sealed messages to whoever listens for a topic, and are strangers: nothing here is believed because a relay says so.
/// Everything runs on the main queue.
final class Relays: NSObject, URLSessionWebSocketDelegate {
    /// The viewer page connects to all of these, so any of them will do here. The same list as in web/relays.js: add at the end and remove late.
    static let known: [String] = {
        #if DEBUG
        if let own = ProcessInfo.processInfo.environment["AKEBONO_RELAYS"] { return own.components(separatedBy: ",") }
        #endif
        return ["wss://nos.lol", "wss://relay.primal.net", "wss://yabu.me", "wss://nostr.mom", "wss://offchain.pub", "wss://nostr.bitcoiner.social"]
    }()
    /// Enough that one may fail, few enough for a battery.
    private static let atOnce = 3

    private final class Relay {
        let url: URL
        var socket: URLSessionWebSocketTask?
        var ready = false, failures = 0, notBefore = Date.distantPast
        init(_ url: URL) { self.url = url }
    }

    var onReachable: (Bool) -> Void = { _ in }
    var onSealed: (_ topic: String, _ content: String) -> Void = { _, _ in }

    private let all = known.compactMap { URL(string: $0) }.map { Relay($0) }
    private lazy var http = URLSession(configuration: .ephemeral, delegate: self, delegateQueue: .main)
    private let signer = Nostr.Signer()
    private var topics: [String] = []
    private var seen = Set<String>(), order: [String] = []
    private var reachable = false, closed = false
    private var filling: Timer?, pinging: Timer?

    override init() {
        super.init()
        pinging = .scheduledTimer(withTimeInterval: 25, repeats: true) { [weak self] _ in self?.ping() }
    }

    func fill() {
        filling?.invalidate()
        if closed { return }
        let now = Date(), idle = all.filter { $0.socket == nil }.sorted { $0.failures < $1.failures }
        for relay in idle.filter({ $0.notBefore <= now }).prefix(max(0, Self.atOnce - (all.count - idle.count))) { open(relay) }
        if all.count(where: { $0.socket != nil }) < Self.atOnce, let next = all.filter({ $0.socket == nil }).map(\.notBefore).min() {
            filling = .scheduledTimer(withTimeInterval: max(0.5, next.timeIntervalSince(now)), repeats: false) { [weak self] _ in self?.fill() }
        }
    }

    /// The network changed, or iOS let this app run again: do not sit out the wait, and find out now which connections are dead.
    func hurry() { for relay in all { relay.notBefore = .distantPast; relay.failures = 0 }; ping(); fill() }

    func listen(_ to: [String]) {
        if to == topics { return }
        topics = to
        for relay in all where relay.socket != nil { listen(relay) }
    }

    func publish(_ topic: String, _ content: String) {
        let event = signer.event(topic, content, at: Int(Date().timeIntervalSince1970))
        for relay in all { relay.socket?.send(.string(event)) { _ in } }
    }

    func close() {
        closed = true
        filling?.invalidate(); pinging?.invalidate()
        http.invalidateAndCancel()
        for relay in all { relay.socket = nil }
    }

    private func open(_ relay: Relay) {
        trace("relay \(relay.url) open")
        let socket = http.webSocketTask(with: relay.url)
        socket.maximumMessageSize = 100_000
        relay.socket = socket
        relay.ready = false
        hear(relay, socket)
        socket.resume()
        // Some networks swallow the attempt without a word.
        DispatchQueue.main.asyncAfter(deadline: .now() + 10) { [weak self] in if relay.socket === socket, !relay.ready { self?.lost(relay, socket) } }
    }

    private func listen(_ relay: Relay) {
        if topics.isEmpty { relay.socket?.send(.string(#"["CLOSE","a"]"#)) { _ in }; relay.ready = true; return }
        let asks: [Any] = ["REQ", "a", ["kinds": [Nostr.kind], "#x": topics, "limit": 0] as JSON]
        guard let data = try? JSONSerialization.data(withJSONObject: asks) else { return }
        relay.socket?.send(.string(String(decoding: data, as: UTF8.self))) { _ in }
    }

    private func ping() {
        for relay in all {
            guard let socket = relay.socket, relay.ready else { continue }
            var answered = false
            socket.sendPing { error in DispatchQueue.main.async { answered = error == nil } }
            DispatchQueue.main.asyncAfter(deadline: .now() + 8) { [weak self] in if !answered { self?.lost(relay, socket) } }
        }
    }

    private func hear(_ relay: Relay, _ socket: URLSessionWebSocketTask) {
        socket.receive { [weak self] result in
            DispatchQueue.main.async {
                guard let self, relay.socket === socket, !self.closed else { return }
                guard case .success(let message) = result else { trace("relay receive \(result)"); return self.lost(relay, socket) }
                if case .string(let text) = message, let row = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [Any] { self.receive(relay, row) }
                self.hear(relay, socket)
            }
        }
    }

    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didOpenWithProtocol: String?) {
        if let relay = all.first(where: { $0.socket === webSocketTask }) { trace("relay is open"); listen(relay); changed() }
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        trace("relay ended \(String(describing: error))")
        if let socket = task as? URLSessionWebSocketTask, let relay = all.first(where: { $0.socket === socket }) { lost(relay, socket) }
    }

    private func lost(_ relay: Relay, _ socket: URLSessionWebSocketTask) {
        guard relay.socket === socket, !closed else { return }
        relay.socket = nil
        relay.ready = false
        relay.notBefore = Date() + min(3600, pow(2, Double(min(relay.failures, 12))))
        relay.failures += 1
        socket.cancel()
        changed()
        fill()
    }

    /// This relay does not serve us; the next in the list takes its place.
    private func leave(_ relay: Relay) { relay.failures = 20; if let socket = relay.socket { lost(relay, socket) } }

    private func receive(_ relay: Relay, _ message: [Any]) {
        let kind = message.first as? String
        trace("relay says \(kind ?? "?")")
        if kind == "EOSE" { relay.ready = true; relay.failures = 0; changed() }
        if kind == "CLOSED" { leave(relay) }
        if kind == "OK", message.count > 2, message[2] as? Bool == false {
            let why = message.count > 3 ? message[3] as? String ?? "" : ""
            if !why.hasPrefix("rate-limited"), !why.hasPrefix("duplicate") { leave(relay) }
        }
        guard kind == "EVENT", message.count > 2, let event = message[2] as? JSON, let id = event["id"] as? String, seen.insert(id).inserted else { return }
        order.append(id)
        if order.count > 512 { seen.remove(order.removeFirst()) }
        if let topic = (event["tags"] as? [[String]])?.first(where: { $0.first == "x" && $0.count > 1 })?[1], topics.contains(topic) { onSealed(topic, event.text("content")) }
    }

    private func changed() {
        let now = all.contains { $0.socket != nil && $0.ready }
        if now != reachable { reachable = now; onReachable(now) }
    }
}
