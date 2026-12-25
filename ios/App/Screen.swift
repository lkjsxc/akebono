import AVFoundation
import WebRTC

enum ScreenResult { case started, cancelled, ended(String) }

/// Where the pictures come from: the screen, or for the simulator, which has no screen to capture, a made-up one.
protocol Screen: AnyObject {
    var pace: Pace { get }
    /// In pixels, as sent. Known once a picture has come.
    var size: CGSize { get }
    /// Whether anyone watches.
    var active: Bool { get set }
    /// The size changed. On the main queue.
    var onChange: () -> Void { get set }
    /// Says when it has started and, later, when it has ended by itself. On the main queue.
    func start(_ done: @escaping (ScreenResult) -> Void)
    func stop()
    /// Sends the last picture once more: a still screen sends none, and a new viewer needs one.
    func again()
    /// The person chose another size.
    func resize()
}

func makeScreen(_ source: RTCVideoSource, _ sound: Sound) -> Screen {
    #if DEBUG
    if ProcessInfo.processInfo.environment["AKEBONO_MADE_UP"] != nil { return MadeUpScreen(source, sound) }
    #endif
    return Capture(source, sound)
}

/// The way of a picture into WebRTC, on one queue.
final class Sink: @unchecked Sendable {
    let queue = DispatchQueue(label: "akebono.screen", qos: .userInteractive)
    let pace = Pace()
    private let source: RTCVideoSource, capturer: RTCVideoCapturer
    private var last: RTCCVPixelBuffer?, stamp: Int64 = 0
    private(set) var active = false

    init(_ source: RTCVideoSource) { self.source = source; capturer = RTCVideoCapturer(delegate: source) }

    func set(active: Bool) { queue.async { self.active = active } }
    func clear() { queue.async { self.last = nil } }

    /// On the queue. `seconds` is when the screen showed it, by the clock that CACurrentMediaTime reads.
    func push(_ picture: RTCCVPixelBuffer, _ seconds: Double) {
        pace.one(seconds)
        last = picture
        if active { send(picture, seconds) }
    }

    func again() { queue.async { if self.active, let last = self.last { self.send(last, CACurrentMediaTime()) } } }

    private func send(_ picture: RTCCVPixelBuffer, _ seconds: Double) {
        // Never back in time: a repeated picture may have been stamped after one still on its way.
        stamp = max(stamp + 1, Int64(seconds * 1e9))
        source.capturer(capturer, didCapture: RTCVideoFrame(buffer: picture, rotation: ._0, timeStampNs: stamp))
    }
}

#if DEBUG
/// Bars that move by the same step each time, and a tone. It turns on its side after twelve seconds, and back after twelve more.
final class MadeUpScreen: Screen {
    var pace: Pace { sink.pace }
    private(set) var size = CGSize.zero
    var active = false { didSet { sink.set(active: active) } }
    var onChange: () -> Void = {}
    private let sink: Sink, sound: Sound
    private var timer: DispatchSourceTimer?
    private var pool: CVPixelBufferPool?, made = CGSize.zero, count = 0

    init(_ source: RTCVideoSource, _ sound: Sound) { sink = Sink(source); self.sound = sound }

    func start(_ done: @escaping (ScreenResult) -> Void) {
        let timer = DispatchSource.makeTimerSource(flags: .strict, queue: sink.queue)
        timer.schedule(deadline: .now(), repeating: 1.0 / 60, leeway: .nanoseconds(0))
        timer.setEventHandler { [weak self] in self?.draw() }
        timer.resume()
        self.timer = timer
        done(.started)
    }
    func stop() { timer?.cancel(); timer = nil; sink.clear() }
    func again() { sink.again() }
    func resize() {}

    private func draw() {
        let wide = count / 720 % 2 == 1, long = Quality.side > 0 ? min(Quality.side, 2622) : 2622, short = long * 1206 / 2622 / 2 * 2
        let now = wide ? CGSize(width: long, height: short) : CGSize(width: short, height: long)
        if now != made {
            made = now
            let kind = [kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_420YpCbCr8BiPlanarFullRange, kCVPixelBufferWidthKey: Int(now.width), kCVPixelBufferHeightKey: Int(now.height),
                kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary] as [CFString: Any]
            pool = nil
            CVPixelBufferPoolCreate(nil, nil, kind as CFDictionary, &pool)
            DispatchQueue.main.async { self.size = now; self.onChange() }
        }
        var made: CVPixelBuffer?
        guard let pool, CVPixelBufferPoolCreatePixelBuffer(nil, pool, &made) == kCVReturnSuccess, let picture = made else { return }
        CVPixelBufferLockBaseAddress(picture, [])
        for plane in 0..<2 {
            let row = CVPixelBufferGetBytesPerRowOfPlane(picture, plane), rows = CVPixelBufferGetHeightOfPlane(picture, plane)
            guard let base = CVPixelBufferGetBaseAddressOfPlane(picture, plane) else { continue }
            for y in 0..<rows { memset(base + y * row, plane == 0 ? Int32((y + count * 8) / 40 % 2 == 0 ? 60 : 200) : Int32(110 + y * 30 / rows), row) }
        }
        CVPixelBufferUnlockBaseAddress(picture, [])
        sink.push(RTCCVPixelBuffer(pixelBuffer: picture), CACurrentMediaTime())

        let format = AVAudioFormat(standardFormatWithSampleRate: 48_000, channels: 2)!
        if let tone = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 800) {
            tone.frameLength = 800
            for i in 0..<800 { for c in 0..<2 { tone.floatChannelData![c][i] = 0.2 * sinf(Float((count * 800 + i) % 48_000) * 440 * 2 * .pi / 48_000) } }
            sound.push(tone)
        }
        count += 1
    }
}
#endif
