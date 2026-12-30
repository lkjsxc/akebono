import ReplayKit
import SwiftUI

struct MainView: View {
    @EnvironmentObject private var host: Host
    @State private var pairing: Link?
    @State private var removing: Viewer?
    @State private var choosing: Setting?
    @State private var relaying = false
    @State private var copied = false
    private struct Link: Identifiable { let id: String }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Sky(height: height)
                VStack(alignment: .leading, spacing: 0) {
                    Text(t(head)).font(.system(.largeTitle, weight: .medium)).foregroundStyle(Color.ink).accessibilityAddTraits(.isHeader)
                    Text(sub).font(.callout).foregroundStyle(Color.soft).padding(.top, 4)
                    if host.running { on } else { Button(t("turn_on")) { host.turnOn() }.buttonStyle(Pill(main: true)).padding(.top, 28) }
                }
                .padding(EdgeInsets(top: 0, leading: 24, bottom: 32, trailing: 24))
                .frame(maxWidth: 640, alignment: .leading)
            }
        }
        .background(Color.paper.ignoresSafeArea())
        .ignoresSafeArea(edges: .top)
        #if DEBUG
        .task {
            let show = ProcessInfo.processInfo.environment["AKEBONO_SHOW"]
            if show == "pair" { pairing = Link(id: host.link()) }
            if show == "relay" { relaying = true }
            choosing = Setting.all(host.hardware).first { $0.id == show }
        }
        #endif
        .sheet(item: $pairing) { link in
            Sheet(title: t("pair_title"), about: t("pair_text")) {
                Code(text: link.id).frame(maxWidth: .infinity).padding(.top, 20).accessibilityLabel(t("pair_title"))
                ShareLink(item: link.id) { Text(t("pair_send")) }.buttonStyle(Pill(main: true)).padding(.top, 20)
                Button(t("close")) { pairing = nil }.buttonStyle(Pill(main: false)).padding(.top, 10)
            }
        }
        .sheet(item: $removing) { viewer in
            Sheet(title: t("remove_title", label(viewer)), about: t("remove_text")) {
                Button(t("remove")) { removing = nil; host.remove(viewer) }.buttonStyle(Pill(main: true)).padding(.top, 24)
                Button(t("keep")) { removing = nil }.buttonStyle(Pill(main: false)).padding(.top, 10)
            }
        }
        .sheet(item: $choosing) { setting in ChoiceSheet(setting: setting) { choosing = nil; setting.set($0); host.tune(again: setting.again) } }
        .sheet(isPresented: $relaying) { RelaySheet { relaying = false } }
        // Before every other page: someone waits for the answer.
        .onChange(of: host.asking) { _, name in if name != nil { pairing = nil; removing = nil; choosing = nil; relaying = false } }
        .sheet(isPresented: Binding { host.asking != nil && pairing == nil && removing == nil && choosing == nil && !relaying } set: { _ in }) {
            Sheet(title: t("ask_title", host.asking ?? ""), about: t("ask_text")) {
                Button(t("allow")) { host.answer(true) }.buttonStyle(Pill(main: true)).padding(.top, 24)
                Button(t("refuse")) { host.answer(false) }.buttonStyle(Pill(main: false)).padding(.top, 10)
            }.interactiveDismissDisabled()
        }
    }

    private var head: String {
        !host.running ? "head_off" : !host.connected.isEmpty ? "head_connected" : !host.reachable ? "head_connecting" : host.sharing ? "head_ready" : "head_reachable"
    }
    private var sub: String {
        !host.running ? t("sub_off") : !host.connected.isEmpty ? host.connected.map(\.name).joined(separator: ", ")
            : !host.reachable ? t("sub_connecting") : host.sharing ? t("sub_ready") : t("sub_reachable")
    }
    private var height: CGFloat { !host.running ? -0.35 : !host.connected.isEmpty ? 1.25 : !host.reachable ? 0 : host.sharing ? 0.72 : 0.35 }

    @ViewBuilder private var on: some View {
        if host.sharing {
            Button(t("share_stop")) { host.stopSharing() }.buttonStyle(Pill(main: false)).padding(.top, 20)
        } else if let id = host.broadcastExtensionID {
            HStack(spacing: 16) {
                Text(t("share")).font(.system(.body, weight: .medium)).foregroundStyle(Color.ink).frame(maxWidth: .infinity, alignment: .leading).accessibilityHidden(true)
                BroadcastPicker(id: id, label: t("share")).frame(width: 64, height: 64).background { Circle().strokeBorder(Color.ink, lineWidth: 2) }
            }.padding(.top, 28)
            Button(t("keep")) { host.stopSharing() }.buttonStyle(Pill(main: false)).padding(.top, 14)
        } else {
            if let problem = host.problem { Text(problem).font(.callout).foregroundStyle(Color.link).padding(.top, 20) }
            Button(t("share")) { host.share() }.buttonStyle(Pill(main: true)).disabled(host.starting).padding(.top, 28)
            Text(t("share_note")).font(.subheadline).foregroundStyle(Color.soft).padding(.top, 10)
        }

        Heading(text: t("viewers"))
        Detail(text: t("watch"))
        if host.viewers.all.isEmpty { Detail(text: t("no_viewers")) }
        ForEach(host.viewers.all.sorted { $0.seen > $1.seen }) { viewer in
            Row(name: label(viewer), detail: seen(viewer), action: t("remove")) { removing = viewer }
        }
        Button(t("pair")) { pairing = Link(id: host.link()) }.buttonStyle(Pill(main: host.sharing)).padding(.top, 20)

        Heading(text: t("picture"))
        Detail(text: t("picture_text"))
        ForEach(Setting.all(host.hardware)) { setting in Row(name: setting.title, detail: setting.now, action: t("change")) { choosing = setting } }

        Heading(text: t("relay"))
        Detail(text: OwnRelay.address.isEmpty ? t("relay_none") : t("relay_set", OwnRelay.address))
        Button(t(OwnRelay.address.isEmpty ? "relay_add" : "relay_change")) { relaying = true }.buttonStyle(Pill(main: false)).padding(.top, 14)

        let last = host.connected.isEmpty ? Speed.kept.first : nil
        if let last {
            Heading(text: t("speed"))
            Detail(text: measured(last))
        }
        if last != nil || Speed.captureFailure != nil || !Speed.captureAttempts.isEmpty {
            LinkButton(label: t("speed_copy")) { UIPasteboard.general.string = everything(); copied.toggle() }.sensoryFeedback(.success, trigger: copied)
        }
        Button(t("turn_off")) { host.turnOff() }.buttonStyle(Pill(main: false)).padding(.top, 36)
    }

    /// Browsers of one kind have one name, so two of them are told apart by the end of their keys.
    private func label(_ viewer: Viewer) -> String {
        let name = viewer.name.isEmpty ? t("unnamed") : viewer.name
        return host.viewers.all.count(where: { $0.name == viewer.name }) > 1 ? "\(name) (\(viewer.key.suffix(4)))" : name
    }
    private func seen(_ viewer: Viewer) -> String {
        if host.connected.contains(where: { $0.key == viewer.key }) { return t("head_connected") }
        return Date().timeIntervalSince(viewer.seen) < 60 ? t("seen_now") : t("seen", viewer.seen.formatted(.relative(presentation: .named)))
    }
    private func measured(_ last: JSON) -> String {
        func n(_ key: String) -> Int { Int(last.number(key) ?? 0) }
        let chip = (last["hardware"] as? Bool).map { t($0 ? "speed_hardware" : "speed_software") } ?? ""
        return [t("speed_picture", n("width"), n("height"), n("framesPerSecond")),
            t("speed_encoding", last.number("encodeMs") ?? 0, last.number("encodeWorstMs") ?? 0, last.text("codec"), chip),
            last.number("roundTripMs").map { t(last["relayed"] as? Bool == true ? "speed_relayed" : "speed_direct", $0) } ?? ""]
            .filter { !$0.isEmpty }.joined(separator: "\n")
    }
    /// Copying it is the only way it leaves the device.
    private func everything() -> String {
        var system = utsname()
        uname(&system)
        let model = withUnsafeBytes(of: &system.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
        var about: JSON = ["device": model, "ios": UIDevice.current.systemVersion, "akebono": Bundle.main.infoDictionary?["CFBundleShortVersionString"] ?? "", "connections": Speed.kept]
        about["lastCaptureFailure"] = Speed.captureFailure
        about["lastCaptureAttempts"] = Speed.captureAttempts
        return String(decoding: (try? JSONSerialization.data(withJSONObject: about, options: [.prettyPrinted, .sortedKeys])) ?? Data(), as: UTF8.self)
    }
}

/// The system's own button for sharing through the broadcast extension. Only a tap on it can open that picker.
private struct BroadcastPicker: UIViewRepresentable {
    let id: String, label: String

    func makeUIView(context: Context) -> RPSystemBroadcastPickerView {
        let picker = RPSystemBroadcastPickerView(frame: CGRect(x: 0, y: 0, width: 64, height: 64))
        picker.showsMicrophoneButton = false
        picker.tintColor = UIColor(Color.ink)
        return picker
    }
    func updateUIView(_ picker: RPSystemBroadcastPickerView, context: Context) {
        picker.preferredExtension = id
        // The button inside is what is touched and what VoiceOver reads.
        for case let button as UIButton in picker.subviews {
            button.frame = picker.bounds
            button.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            button.imageView?.tintColor = UIColor(Color.ink)
            button.accessibilityLabel = label
        }
    }
}

/// One row under "Picture": what may be chosen, and which numbers may be typed.
struct Setting: Identifiable {
    struct Choice { let value: Int, name: String, effect: String }
    struct Exact { let range: ClosedRange<Int>, unit: String }
    let id: String, value: Int, choices: [Choice], exact: Exact?, named: (Int) -> String, again: Bool, set: (Int) -> Void

    var title: String { t(id) }
    var about: String { t("\(id)_text") }
    var now: String { choices.first { $0.value == value }?.name ?? named(value) }

    @MainActor static func all(_ hardware: [String]) -> [Setting] {
        let screen = Int(max(UIScreen.main.nativeBounds.width, UIScreen.main.nativeBounds.height)), fastest = max(60, UIScreen.main.maximumFramesPerSecond)
        func list(_ id: String, _ values: [Int], _ named: (Int) -> String) -> [Choice] { values.map { Choice(value: $0, name: named($0), effect: t("\(id)_\($0)")) } }
        func auto(_ id: String) -> Choice { Choice(value: 0, name: t("auto"), effect: t("\(id)_auto")) }
        let mbps = { t("mbps", $0) }, pixels = { t("pixels", $0) }, fps = { t("fps", $0) }, ms = { $0 == 0 ? t("hold_none") : t("ms", $0) }
        var all = [
            Setting(id: "bitrate", value: Quality.mbps, choices: [auto("bitrate")] + list("bitrate", [5, 10, 20, 35, 50], mbps), exact: Exact(range: 1...150, unit: t("unit_mbps")), named: mbps, again: false) { Quality.mbps = $0 },
            Setting(id: "size", value: Quality.side, choices: [auto("size")] + list("size", [1920, 1600, 1280].filter { $0 < screen }, pixels), exact: Exact(range: 320...screen, unit: t("unit_pixels")), named: pixels, again: false) { Quality.side = $0 },
            Setting(id: "rate", value: Quality.fps, choices: list("rate", fastest > 100 ? [60, 30, 120] : [60, 30], fps), exact: Exact(range: 5...fastest, unit: t("unit_fps")), named: fps, again: false) { Quality.fps = $0 },
            Setting(id: "hold", value: Quality.hold, choices: list("hold", [0, 10, 40], ms), exact: Exact(range: 0...500, unit: t("unit_ms")), named: ms, again: true) { Quality.hold = $0 },
        ]
        if hardware.contains("H265") {
            let h264 = Choice(value: 1, name: "H.264", effect: t("codec_h264"))
            all.append(Setting(id: "codec", value: Quality.h264Only, choices: [auto("codec"), h264], exact: nil, named: { _ in "" }, again: true) { Quality.h264Only = $0 })
        }
        return all
    }
}

private struct ChoiceSheet: View {
    let setting: Setting, choose: (Int) -> Void
    @State private var typed = ""
    @State private var wrong = false
    @FocusState private var typing: Bool

    var body: some View {
        Sheet(title: setting.title, about: setting.about) {
            VStack(spacing: 4) {
                ForEach(setting.choices, id: \.value) { choice in
                    let chosen = choice.value == setting.value
                    Button { choose(choice.value) } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(choice.name).font(.system(.body, weight: chosen ? .medium : .regular)).foregroundStyle(Color.ink)
                            Text(choice.effect).font(.subheadline).foregroundStyle(Color.soft)
                        }
                        .multilineTextAlignment(.leading)
                        .padding(.horizontal, 16).padding(.vertical, 10)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background { if chosen { RoundedRectangle(cornerRadius: 14).strokeBorder(Color.ink, lineWidth: 2) } }
                        .contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityAddTraits(chosen ? .isSelected : [])
                }
            }.padding(.top, 12)
            if let exact = setting.exact {
                let range = t("exact_range", exact.range.lowerBound, exact.range.upperBound)
                HStack(spacing: 10) {
                    Text(t("exact"))
                    VStack(spacing: 4) {
                        TextField("", text: $typed, prompt: Text(range).foregroundStyle(Color.soft)).keyboardType(.numberPad).focused($typing).accessibilityLabel("\(t("exact")), \(range)")
                        Rectangle().fill(wrong ? Color.sun : .ink).frame(height: 1)
                    }
                    Text(exact.unit)
                    LinkButton(label: t("exact_use")) { if let n = Int(typed), exact.range.contains(n) { choose(n) } else { wrong = true; typing = true } }.padding(.leading, 10)
                }
                .font(.body).foregroundStyle(Color.ink).padding(.horizontal, 16).padding(.top, 8)
                if wrong { Text(range).font(.subheadline).foregroundStyle(Color.link).padding(.horizontal, 16) }
            }
        }
        .onAppear { if !setting.choices.contains(where: { $0.value == setting.value }) { typed = String(setting.value) } }
    }
}

private struct RelaySheet: View {
    let close: () -> Void
    @State private var address = OwnRelay.address
    @State private var secret = ""
    @State private var wrong = false
    @FocusState private var field: Int?

    var body: some View {
        Sheet(title: t("relay"), about: t("relay_text")) {
            VStack(alignment: .leading, spacing: 4) {
                TextField("", text: $address, prompt: Text(t("relay_address")).foregroundStyle(Color.soft))
                    .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled().focused($field, equals: 0).accessibilityLabel(t("relay_address"))
                Rectangle().fill(wrong ? Color.sun : .ink).frame(height: 1)
                if wrong { Text(t("relay_wrong")).font(.subheadline).foregroundStyle(Color.link) }
                SecureField("", text: $secret, prompt: Text(t("relay_secret")).foregroundStyle(Color.soft)).focused($field, equals: 1).padding(.top, 16).accessibilityLabel(t("relay_secret"))
                Rectangle().fill(Color.ink).frame(height: 1)
            }.font(.body).foregroundStyle(Color.ink).padding(.top, 20)
            Button(t("relay_save")) {
                let a = address.trimmingCharacters(in: .whitespaces), s = secret.trimmingCharacters(in: .whitespaces)
                wrong = !OwnRelay.accepts(a)
                if wrong { field = 0 } else if s.isEmpty { field = 1 } else { OwnRelay.set(a, s); close() }
            }.buttonStyle(Pill(main: true)).padding(.top, 24)
            if !OwnRelay.address.isEmpty { Button(t("remove")) { OwnRelay.set("", ""); close() }.buttonStyle(Pill(main: false)).padding(.top, 10) }
            Button(t("close"), action: close).buttonStyle(Pill(main: false)).padding(.top, 10)
        }.onAppear { field = 0 }
    }
}
