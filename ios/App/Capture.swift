// The simulator has no ScreenCaptureKit, and on a Mac the app runs only for tests. There MadeUpScreen stands in.
#if canImport(ScreenCaptureKit) && !targetEnvironment(macCatalyst)
import AVFoundation
import ScreenCaptureKit
import UIKit
import WebRTC

/// The whole screen, through ScreenCaptureKit, which since iOS 27 does this inside the app itself: no extension and no second process. The person chooses
/// in the system's own picker each time. In the background it goes on because Info.plist names the mode "screen-capture".
final class Capture: NSObject, Screen, SCStreamDelegate, SCStreamOutput {
    var pace: Pace { sink.pace }
    private(set) var size = CGSize.zero
    var active = false { didSet { sink.set(active: active) } }
    var onChange: () -> Void = {}
    private let sink: Sink, sound: Sound
    private let hearing = DispatchQueue(label: "akebono.sound", qos: .userInteractive)
    private var stream: SCStream?
    private var step = CaptureStart.picker
    private var observer: PickerObserver?
    private var attempt = CaptureAttempt(.display)
    private var attempts: [JSON] = []
    private var done: ((ScreenResult) -> Void)?
    private(set) var about = ""

    init(_ source: RTCVideoSource, _ sound: Sound) { sink = Sink(source); self.sound = sound }

    func start(_ done: @escaping (ScreenResult) -> Void) {
        self.done = done
        present(.display)
    }

    private var foreground: Bool {
        UIApplication.shared.connectedScenes.contains { $0.activationState == .foregroundActive }
    }

    private func present(_ method: CaptureAttempt.Method) {
        guard done != nil else { return }
        attempt = CaptureAttempt(method)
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
        switch method {
        case .display: picker.present(using: .display)
        case .present: picker.present()
        }
        attempt.details["returnedMs"] = attempt.elapsed()
    }

    func stop() {
        done = nil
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

    private func fail(_ failure: CaptureFailure) {
        guard let done else { return } // Stopped or replaced while the callback was on its way.
        if step == .picker {
            attempt.details["foregroundAtEnd"] = foreground
            attempt.details["activeAtEnd"] = SCContentSharingPicker.shared.isActive
        }
        if step != .sharing {
            attempts.append(attempt.result(failure))
            Speed.captureAttempts = attempts
        }
        // A refusal or cancellation always ends the request. Only retry a silent picker or a
        // presentation the OS could not start, while the app is still in front.
        let code = (failure.error as? SCStreamError)?.code
        let unsupported = code == .invalidParameter || code == .notSupported || code == .failedToStart
        if attempt.mayRetry(failure, foreground: foreground, unsupported: unsupported) {
            leavePicker()
            DispatchQueue.main.async { [weak self] in self?.present(.present) }
            return
        }
        stop()
        done(.ended(failure))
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
        if type == .audio { return sound.push(sample) }
        guard type == .screen, sample.isValid, sample.presentationTimeStamp.isNumeric, let picture = sample.imageBuffer else { return }
        let rows = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[SCStreamFrameInfo: Any]], info = rows?.first ?? [:]
        let way = (info[.videoOrientation] as? NSNumber).flatMap { CGImagePropertyOrientation(rawValue: $0.uint32Value) } ?? .up
        // By the name's own meaning left and right would be the other way round. Those who show ReplayKit's pictures, which say it in the same words, found this.
        // Not yet seen on a device with ScreenCaptureKit.
        let turn: RTCVideoRotation = switch way { case .left, .leftMirrored: ._90; case .down, .downMirrored: ._180; case .right, .rightMirrored: ._270; default: ._0 }
        let points = (info[.contentRect] as? NSDictionary).flatMap { CGRect(dictionaryRepresentation: $0) }
        let part = Picture.part(points, (info[.scaleFactor] as? NSNumber)?.doubleValue, CVPixelBufferGetWidth(picture), CVPixelBufferGetHeight(picture))
        let now = sink.push(picture, sample.presentationTimeStamp.seconds, turn, part: part)
        if now == seen { return }
        seen = now
        let code = CVPixelBufferGetPixelFormatType(picture), letters = String([24, 16, 8, 0].map { Character(UnicodeScalar(UInt8(truncatingIfNeeded: code >> $0))) })
        let about = "\(letters) \(CVPixelBufferGetWidth(picture))x\(CVPixelBufferGetHeight(picture)), way \(way.rawValue), content \(info[.contentRect] ?? "-"), scale \(info[.scaleFactor] ?? "-"), content scale \(info[.contentScale] ?? "-")"
        DispatchQueue.main.async {
            guard self.stream === stream else { return }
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
