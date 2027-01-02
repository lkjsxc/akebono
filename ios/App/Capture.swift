// The simulator has no ScreenCaptureKit, and on a Mac the app runs only for tests. There MadeUpScreen stands in.
#if canImport(ScreenCaptureKit) && !targetEnvironment(macCatalyst)
import AVFoundation
import ScreenCaptureKit
import UIKit
import WebRTC

/// Start with ScreenCaptureKit. If it stays silent in the foreground, also offer the
/// system broadcast button. Both routes require a choice in Apple's own UI.
final class Capture: NSObject, Screen, SCStreamDelegate, SCStreamOutput {
    var pace: Pace { sink.pace }
    private(set) var size = CGSize.zero
    var active = false { didSet { sink.set(active: active) } }
    var onChange: () -> Void = {}
    private let sink: Sink, sound: Sound
    private let hearing = DispatchQueue(label: "akebono.sound", qos: .userInteractive)
    private let audio = CaptureAudio()
    private var stream: SCStream?
    private var step = CaptureStart.picker
    private var observer: PickerObserver?
    private var attempt = CaptureAttempt(.display)
    private var attempts: [JSON] = []
    private var listener: BroadcastListener?
    private var broadcast: BroadcastSocket?
    private var offer: CaptureAttempt?
    private var done: ((ScreenResult) -> Void)?
    private(set) var about = ""

    init(_ source: RTCVideoSource, _ sound: Sound) { sink = Sink(source); self.sound = sound }

    func start(_ done: @escaping (ScreenResult) -> Void) {
        self.done = done
        present()
    }

    private var foreground: Bool {
        UIApplication.shared.connectedScenes.contains { $0.activationState == .foregroundActive }
    }

    private func present() {
        attempt = CaptureAttempt(.display)
        let picker = SCContentSharingPicker.shared
        let ready = foreground, available = picker.isAvailable, busy = picker.isActive
        attempt.details["foreground"] = ready
        attempt.details["keyWindow"] = UIApplication.shared.connectedScenes.contains { ($0 as? UIWindowScene)?.keyWindow != nil }
        attempt.details["available"] = available
        attempt.details["alreadyActive"] = busy
        guard ready, available, !busy else { return fail(CaptureFailure("unavailable", source: "app")) }
        let observer = PickerObserver(self)
        self.observer = observer
        picker.add(observer)
        picker.isActive = true
        attempt.details["active"] = picker.isActive
        watch()
        picker.present(using: .display)
        attempt.details["returnedMs"] = attempt.elapsed()
        DispatchQueue.main.asyncAfter(deadline: .now() + 5) { [weak self] in
            guard let self, self.done != nil, self.step == .picker, self.foreground else { return }
            self.offerBroadcast()
        }
    }

    func stop() {
        audio.select(nil)
        if done != nil, step != .sharing {
            let cancelled = CaptureFailure("cancelled", CocoaError(.userCancelled), source: "cancel")
            record(cancelled)
            if step == .picker, let offer { Speed.captureAttempts = attempts + [offer.result(cancelled)] }
        }
        done = nil
        closeListener()
        broadcast?.stop()
        broadcast = nil
        active = false
        leavePicker()
        let old = stream
        stream = nil
        Task { try? await old?.stopCapture() }
        sink.clear()
    }

    func again() { sink.again() }

    private func watch() {
        guard let seconds = step.seconds else { return }
        DispatchQueue.main.asyncAfter(deadline: .now() + .seconds(seconds)) { [weak self, step, method = attempt.method] in
            guard let self, self.attempt.method == method, step != .picker || self.observer != nil,
                  let failure = self.step.timeout(waitingFor: step) else { return }
            self.fail(failure)
        }
    }

    private func record(_ failure: CaptureFailure) {
        if step == .picker {
            attempt.details["foregroundAtEnd"] = foreground
            attempt.details["activeAtEnd"] = SCContentSharingPicker.shared.isActive
        }
        attempts.append(attempt.result(failure))
        Speed.captureAttempts = attempts
    }

    private func fail(_ failure: CaptureFailure) {
        guard let done else { return }
        let code = (failure.error as? SCStreamError)?.code
        let unsupported = code == .invalidParameter || code == .notSupported || code == .failedToStart
        if step == .picker, attempt.mayOfferBroadcast(failure, foreground: foreground || offer != nil, unsupported: unsupported) {
            if offer == nil { offerBroadcast() }
            if let offer, listener != nil {
                record(failure)
                leavePicker()
                attempt = offer
                step = .broadcast
                Speed.captureAttempts = attempts + [attempt.result(CaptureFailure("broadcast", source: "offered"))]
                watch()
                return
            }
        }
        if step != .sharing { record(failure) }
        self.done = nil
        stop()
        done(.ended(failure))
    }

    /// There is no "sheet appeared" callback. A person may still be reading it after five
    /// seconds, so leave the original choice open until its deadline or a broadcast starts.
    private func offerBroadcast() {
        guard let done, offer == nil else { return }
        var offered = CaptureAttempt(.broadcast)
        attempt.details["fallbackMs"] = attempt.elapsed()
        guard let url = Bundle.main.builtInPlugInsURL?.appendingPathComponent("Upload.appex"),
              let id = Bundle(url: url)?.bundleIdentifier else {
            attempt.details["extensionInstalled"] = false
            return
        }
        attempt.details["extensionInstalled"] = true
        do {
            listener = try BroadcastListener(BroadcastSocket.path()) { [weak self] result in
                guard let self, self.listener != nil, self.step == .picker || self.step == .broadcast else { return }
                switch result {
                case .success(let peer): self.connected(peer)
                case .failure(let error): self.fail(CaptureFailure("accept", error, source: "broadcast"))
                }
            }
            offered.details["appGroup"] = true
            offer = offered
            Speed.captureAttempts = [attempt.result(CaptureFailure("picker", source: "pending")),
                                     offered.result(CaptureFailure("broadcast", source: "offered"))]
            done(.offerBroadcast(id))
        } catch {
            attempt.details["broadcastSetupDomain"] = (error as NSError).domain
            attempt.details["broadcastSetupCode"] = (error as NSError).code
        }
    }

    private func closeListener() {
        listener?.cancel()
        listener = nil
        if offer != nil { done?(.offerBroadcast(nil)) }
        offer = nil
    }

    private func connected(_ peer: BroadcastSocket) {
        guard let offer, done != nil else { return }
        if step == .picker { record(CaptureFailure("picker", source: "broadcast")) }
        leavePicker()
        closeListener()
        broadcast = peer
        attempt = offer
        attempt.details["connectedMs"] = attempt.elapsed()
        step = .firstPicture
        Speed.captureAttempts = attempts + [attempt.result(CaptureFailure("firstPicture", source: "pending"))]
        watch()
        // Don't block the sink queue on a still picture. It also serves new viewers.
        DispatchQueue.global(qos: .userInteractive).async { [weak self] in
            do {
                while true {
                    let sample = try autoreleasepool { try peer.receive() }
                    guard let self else { return }
                    switch sample {
                    case .video(let picture, let seconds, let orientation):
                        self.sink.queue.sync {
                            let way = CGImagePropertyOrientation(rawValue: orientation) ?? .up
                            self.pictureFromStream(picture, seconds, way, part: nil, detail: "ReplayKit", from: nil)
                        }
                    case .audio(let audio): self.audio.receive(from: peer) { self.sound.push(audio) }
                    }
                }
            } catch {
                DispatchQueue.main.async { [weak self] in
                    guard let self, self.broadcast === peer else { return }
                    self.fail(CaptureFailure(self.step.rawValue, error, source: "broadcast"))
                }
            }
        }
    }

    private func leavePicker() {
        guard let observer else { return }
        self.observer = nil
        SCContentSharingPicker.shared.isActive = false
        SCContentSharingPicker.shared.remove(observer)
    }

    /// iOS lets none of this change while the stream runs. A smaller size chosen meanwhile is made by `Sink`, a larger one has to wait for the next time.
    private func configuration() -> SCStreamConfiguration {
        let screen = UIScreen.main.nativeBounds.size // Upright, however the device is held.
        let scale = Quality.side > 0 ? min(1, CGFloat(Quality.side) / max(screen.width, screen.height)) : 1
        let even = { (side: CGFloat) in Int((side * scale / 2).rounded()) * 2 } // As encoders ask.
        let configuration = SCStreamConfiguration()
        configuration.width = even(screen.width)
        configuration.height = even(screen.height)
        configuration.capturesAudio = true
        return configuration
    }

    private func begin(_ filter: SCContentFilter) {
        guard done != nil, stream == nil else { return } // Let go of, or chosen twice.
        closeListener()
        attempt.details["selectedMs"] = attempt.elapsed()
        attempt.details["style"] = filter.style.rawValue
        step = .stream
        let stream = SCStream(filter: filter, configuration: configuration(), delegate: self)
        do {
            try stream.addStreamOutput(self, type: .screen, sampleHandlerQueue: sink.queue)
            try stream.addStreamOutput(self, type: .audio, sampleHandlerQueue: hearing)
        } catch { return fail(CaptureFailure("outputs", error)) }
        self.stream = stream
        watch()
        stream.startCapture { [weak self] error in
            DispatchQueue.main.async {
                // Let go of while it was starting, when iOS may refuse to stop it.
                guard let self, self.stream === stream else { if error == nil { stream.stopCapture { _ in } }; return }
                self.leavePicker()
                if let error { return self.fail(CaptureFailure("stream", error)) }
                self.attempt.details["startedMs"] = self.attempt.elapsed()
                self.step.started(hasPicture: self.size != .zero)
                if self.step == .sharing { self.started() } else { self.watch() }
            }
        }
    }

    private func started() {
        attempts.append(attempt.result())
        Speed.captureAttempts = attempts
        done?(.started)
        if let stream { audio.select(stream) } else { audio.select(broadcast) }
    }

    // A callback already queued by the previous presentation must not answer the next one.
    private final class PickerObserver: NSObject, SCContentSharingPickerObserver {
        weak var capture: Capture?
        init(_ capture: Capture) { self.capture = capture }

        private func answer(_ body: @escaping (Capture) -> Void) {
            DispatchQueue.main.async {
                guard let capture = self.capture, capture.observer === self, capture.step == .picker else { return }
                body(capture)
            }
        }
        func contentSharingPicker(_ picker: SCContentSharingPicker, didUpdateWith filter: SCContentFilter, for stream: SCStream?) {
            answer { $0.begin(filter) }
        }
        func contentSharingPicker(_ picker: SCContentSharingPicker, didCancelFor stream: SCStream?) {
            answer { $0.fail(CaptureFailure("cancelled", CocoaError(.userCancelled), source: "cancel")) }
        }
        func contentSharingPickerStartDidFailWithError(_ error: any Error) {
            answer { $0.fail(CaptureFailure("picker", error)) }
        }
    }

    // The stream.

    func stream(_ stream: SCStream, didStopWithError error: any Error) {
        DispatchQueue.main.async { if self.stream === stream { self.fail(CaptureFailure(self.step.rawValue, error)) } }
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sample: CMSampleBuffer, of type: SCStreamOutputType) {
        if type == .audio { return audio.receive(from: stream) { sound.push(sample) } }
        guard type == .screen, sample.isValid, sample.presentationTimeStamp.isNumeric, let picture = sample.imageBuffer else { return }
        let rows = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[SCStreamFrameInfo: Any]], info = rows?.first ?? [:]
        let way = (info[.videoOrientation] as? NSNumber).flatMap { CGImagePropertyOrientation(rawValue: $0.uint32Value) } ?? .up
        let points = (info[.contentRect] as? NSDictionary).flatMap { CGRect(dictionaryRepresentation: $0) }
        let part = Picture.part(points, (info[.scaleFactor] as? NSNumber)?.doubleValue, CVPixelBufferGetWidth(picture), CVPixelBufferGetHeight(picture))
        pictureFromStream(picture, sample.presentationTimeStamp.seconds, way, part: part,
            detail: "content \(info[.contentRect] ?? "-"), scale \(info[.scaleFactor] ?? "-"), content scale \(info[.contentScale] ?? "-")", from: stream)
    }

    private func pictureFromStream(_ picture: CVPixelBuffer, _ seconds: Double, _ way: CGImagePropertyOrientation,
                                   part: CGRect?, detail: @autoclosure () -> String, from stream: SCStream?) {
        // By the name's own meaning left and right would be the other way round. Those who show ReplayKit's pictures, which say it in the same words, found this.
        // Not yet seen on a device with ScreenCaptureKit.
        let turn: RTCVideoRotation = switch way { case .left, .leftMirrored: ._90; case .down, .downMirrored: ._180; case .right, .rightMirrored: ._270; default: ._0 }
        let now = sink.push(picture, seconds, turn, part: part)
        if now == seen { return }
        seen = now
        let code = CVPixelBufferGetPixelFormatType(picture), letters = String([24, 16, 8, 0].map { Character(UnicodeScalar(UInt8(truncatingIfNeeded: code >> $0))) })
        let about = "\(letters) \(CVPixelBufferGetWidth(picture))x\(CVPixelBufferGetHeight(picture)), way \(way.rawValue), \(detail())"
        DispatchQueue.main.async {
            guard self.done != nil, self.stream === stream, stream != nil || self.broadcast != nil else { return }
            self.about = about
            if self.size == .zero { self.attempt.details["firstPictureMs"] = self.attempt.elapsed() }
            self.size = now
            if self.step == .firstPicture {
                self.step = .sharing
                self.started()
            } else { self.onChange() }
        }
    }
    /// The size of the last picture. On the sink's queue.
    private var seen = CGSize.zero
}
#endif
