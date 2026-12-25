import AVFoundation
import ScreenCaptureKit
import WebRTC

/// The whole screen, through ScreenCaptureKit, which since iOS 27 does this inside the app itself: no extension and no second process. The person chooses
/// in the system's own picker each time. In the background it goes on because Info.plist names the mode "screen-capture".
final class Capture: NSObject, Screen, SCContentSharingPickerObserver, SCStreamDelegate, SCStreamOutput {
    var pace: Pace { sink.pace }
    private(set) var size = CGSize.zero
    var active = false { didSet { sink.set(active: active) } }
    var onChange: () -> Void = {}
    private let sink: Sink, sound: Sound
    private let hearing = DispatchQueue(label: "akebono.sound", qos: .userInteractive)
    private var stream: SCStream?
    private var done: ((ScreenResult) -> Void)?
    private(set) var about = ""

    init(_ source: RTCVideoSource, _ sound: Sound) { sink = Sink(source); self.sound = sound }

    func start(_ done: @escaping (ScreenResult) -> Void) {
        self.done = done
        let picker = SCContentSharingPicker.shared
        guard picker.isAvailable else { return finish(.ended(t("share_none"))) }
        picker.add(self)
        picker.isActive = true
        picker.present()
    }

    func stop() {
        done = nil
        leavePicker()
        let old = stream
        stream = nil
        Task { try? await old?.stopCapture() }
        sink.clear()
    }

    func again() { sink.again() }

    private func finish(_ result: ScreenResult) {
        let say = done
        if case .started = result {} else { stop() }
        say?(result)
    }
    private func leavePicker() {
        SCContentSharingPicker.shared.remove(self)
        SCContentSharingPicker.shared.isActive = false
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
        leavePicker()
        if stream != nil { return }
        let stream = SCStream(filter: filter, configuration: configuration(), delegate: self)
        do {
            try stream.addStreamOutput(self, type: .screen, sampleHandlerQueue: sink.queue)
            try stream.addStreamOutput(self, type: .audio, sampleHandlerQueue: hearing)
        } catch { return finish(.ended(t("share_failed", error.localizedDescription))) }
        self.stream = stream
        stream.startCapture { [weak self] error in
            DispatchQueue.main.async {
                guard let self, self.stream === stream else { return }
                if let error { self.finish(.ended(t("share_failed", error.localizedDescription))) } else { self.finish(.started) }
            }
        }
    }

    // The picker's answer.

    func contentSharingPicker(_ picker: SCContentSharingPicker, didUpdateWith filter: SCContentFilter, for stream: SCStream?) { DispatchQueue.main.async { self.begin(filter) } }
    func contentSharingPicker(_ picker: SCContentSharingPicker, didCancelFor stream: SCStream?) { DispatchQueue.main.async { if self.stream == nil { self.finish(.cancelled) } } }
    func contentSharingPickerStartDidFailWithError(_ error: any Error) { DispatchQueue.main.async { self.finish(.ended(t("share_failed", error.localizedDescription))) } }

    // The stream.

    func stream(_ stream: SCStream, didStopWithError error: any Error) {
        DispatchQueue.main.async { if self.stream === stream { self.finish(.ended(t("share_ended", error.localizedDescription))) } }
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sample: CMSampleBuffer, of type: SCStreamOutputType) {
        if type == .audio { return sound.push(sample) }
        guard type == .screen, sample.isValid, let picture = sample.imageBuffer else { return }
        let rows = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[SCStreamFrameInfo: Any]], info = rows?.first ?? [:]
        let way = (info[.videoOrientation] as? NSNumber).flatMap { CGImagePropertyOrientation(rawValue: $0.uint32Value) } ?? .up
        let turn: RTCVideoRotation = switch way { case .right, .rightMirrored: ._90; case .down, .downMirrored: ._180; case .left, .leftMirrored: ._270; default: ._0 }
        let part = Self.part(info, CVPixelBufferGetWidth(picture), CVPixelBufferGetHeight(picture))
        let now = sink.push(picture, sample.presentationTimeStamp.seconds, turn, part: part)
        if now == seen { return }
        seen = now
        let code = CVPixelBufferGetPixelFormatType(picture), letters = String([24, 16, 8, 0].map { Character(UnicodeScalar(UInt8(truncatingIfNeeded: code >> $0))) })
        let about = "\(letters) \(CVPixelBufferGetWidth(picture))x\(CVPixelBufferGetHeight(picture)), way \(way.rawValue), content \(info[.contentRect] ?? "-"), scale \(info[.scaleFactor] ?? "-"), content scale \(info[.contentScale] ?? "-")"
        DispatchQueue.main.async { if self.stream === stream { self.about = about; self.size = now; self.onChange() } }
    }
    /// The size of the last picture. On the sink's queue.
    private var seen = CGSize.zero

    /// Where the screen is in the picture, if there are bars beside it. Apple gives it in points. A screen that was fitted in touches two opposite edges,
    /// so whatever does not is a misunderstanding, and then the whole picture is better than a wrong part.
    static func part(_ info: [SCStreamFrameInfo: Any], _ width: Int, _ height: Int) -> CGRect? {
        guard let row = info[.contentRect] as? NSDictionary, let points = CGRect(dictionaryRepresentation: row), let scale = (info[.scaleFactor] as? NSNumber)?.doubleValue else { return nil }
        let even = { (side: CGFloat) in (side * scale / 2).rounded() * 2 }
        let rect = CGRect(x: even(points.minX), y: even(points.minY), width: even(points.width), height: even(points.height))
        let whole = CGRect(x: 0, y: 0, width: width, height: height)
        guard rect.width > 0, rect.height > 0, whole.contains(rect), rect.width >= whole.width - 4 || rect.height >= whole.height - 4,
              rect.width < whole.width - 4 || rect.height < whole.height - 4 else { return nil }
        return rect
    }
}
