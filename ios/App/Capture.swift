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
    /// The screen's shape as asked for last: wider than high or not.
    private var wide = false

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
    func resize() { if let stream { stream.updateConfiguration(configuration()) { _ in } } }

    private func finish(_ result: ScreenResult) {
        let say = done
        if case .started = result {} else { stop() }
        say?(result)
    }
    private func leavePicker() {
        SCContentSharingPicker.shared.remove(self)
        SCContentSharingPicker.shared.isActive = false
    }

    private func configuration() -> SCStreamConfiguration {
        let screen = UIScreen.main.nativeBounds.size, long = max(screen.width, screen.height), short = min(screen.width, screen.height)
        let scale = Quality.side > 0 ? min(1, CGFloat(Quality.side) / long) : 1
        // Even sides, as encoders ask.
        let sides = [long, short].map { Int(($0 * scale / 2).rounded()) * 2 }
        let configuration = SCStreamConfiguration()
        configuration.width = wide ? sides[0] : sides[1]
        configuration.height = wide ? sides[1] : sides[0]
        configuration.capturesAudio = true
        return configuration
    }

    private func begin(_ filter: SCContentFilter) {
        leavePicker()
        if stream != nil { return }
        let bounds = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first?.effectiveGeometry.interfaceOrientation
        wide = bounds?.isLandscape ?? false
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
        sink.push(RTCCVPixelBuffer(pixelBuffer: picture), sample.presentationTimeStamp.seconds)
        let now = CGSize(width: CVPixelBufferGetWidth(picture), height: CVPixelBufferGetHeight(picture))
        DispatchQueue.main.async { if self.stream === stream, now != self.size { self.size = now; self.onChange() } }
    }
}
