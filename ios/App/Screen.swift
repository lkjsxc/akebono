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
    /// What the system hands over, in a few words, for "Copy all measurements".
    var about: String { get }
}

func makeScreen(_ source: RTCVideoSource, _ sound: Sound) -> Screen {
    #if DEBUG
    if ProcessInfo.processInfo.environment["AKEBONO_MADE_UP"] != nil { return MadeUpScreen(source, sound) }
    #endif
    #if canImport(ScreenCaptureKit)
    return Capture(source, sound)
    #else
    return MadeUpScreen(source, sound)
    #endif
}

/// The way of a picture into WebRTC, on one queue.
final class Sink: @unchecked Sendable {
    let queue = DispatchQueue(label: "akebono.screen", qos: .userInteractive)
    let pace = Pace()
    private let source: RTCVideoSource, capturer: RTCVideoCapturer
    private var last: (RTCCVPixelBuffer, RTCVideoRotation)?, stamp: Int64 = 0
    private(set) var active = false

    init(_ source: RTCVideoSource) { self.source = source; capturer = RTCVideoCapturer(delegate: source) }

    func set(active: Bool) { queue.async { self.active = active } }
    func clear() { queue.async { self.last = nil } }

    /// On the queue. `seconds` is when the screen showed it, by the clock that CACurrentMediaTime reads; `turn` is how far a viewer must turn it
    /// clockwise, and `part` where in it the screen is, if not everywhere. Gives the size that viewers see.
    func push(_ picture: CVPixelBuffer, _ seconds: Double, _ turn: RTCVideoRotation, part: CGRect? = nil) -> CGSize {
        pace.one(seconds)
        let whole = CGRect(x: 0, y: 0, width: CVPixelBufferGetWidth(picture), height: CVPixelBufferGetHeight(picture))
        // Others go to the encoder as they are: WebRTC can cut and scale only these.
        let able = RTCCVPixelBuffer.supportedPixelFormats().contains(NSNumber(value: CVPixelBufferGetPixelFormatType(picture)))
        let cut = able ? part ?? whole : whole, long = max(cut.width, cut.height)
        let scale = able && Quality.side > 0 ? min(1, CGFloat(Quality.side) / long) : 1
        let even = { (side: CGFloat) in Int32((side * scale / 2).rounded()) * 2 }
        let buffer = cut == whole && scale == 1 ? RTCCVPixelBuffer(pixelBuffer: picture)
            : RTCCVPixelBuffer(pixelBuffer: picture, adaptedWidth: even(cut.width), adaptedHeight: even(cut.height),
                cropWidth: Int32(cut.width), cropHeight: Int32(cut.height), cropX: Int32(cut.minX), cropY: Int32(cut.minY))
        last = (buffer, turn)
        if active { send(buffer, turn, seconds) }
        let size = CGSize(width: Int(buffer.width), height: Int(buffer.height))
        return turn == ._90 || turn == ._270 ? CGSize(width: size.height, height: size.width) : size
    }

    /// Where the screen is in the picture, if there are bars beside it. Apple gives it in points. A screen that was fitted in touches two opposite edges,
    /// so whatever does not is a misunderstanding, and then the whole picture is better than a wrong part.
    static func part(_ points: CGRect?, _ scale: Double?, _ width: Int, _ height: Int) -> CGRect? {
        guard let points, let scale else { return nil }
        let even = { (side: CGFloat) in (side * scale / 2).rounded() * 2 }
        let rect = CGRect(x: even(points.minX), y: even(points.minY), width: even(points.width), height: even(points.height))
        let whole = CGRect(x: 0, y: 0, width: width, height: height)
        guard rect.width > 0, rect.height > 0, whole.contains(rect), rect.width >= whole.width - 4 || rect.height >= whole.height - 4,
              rect.width < whole.width - 4 || rect.height < whole.height - 4 else { return nil }
        return rect
    }

    func again() { queue.async { if self.active, let (last, turn) = self.last { self.send(last, turn, CACurrentMediaTime()) } } }

    private func send(_ picture: RTCCVPixelBuffer, _ turn: RTCVideoRotation, _ seconds: Double) {
        // Never back in time: a repeated picture may have been stamped after one still on its way.
        stamp = max(stamp + 1, Int64(seconds * 1e9))
        source.capturer(capturer, didCapture: RTCVideoFrame(buffer: picture, rotation: turn, timeStampNs: stamp))
    }
}

#if DEBUG || targetEnvironment(simulator)
/// Bars that move by the same step each time, and a tone. It turns on its side after twelve seconds, and back after twelve more.
final class MadeUpScreen: Screen {
    var pace: Pace { sink.pace }
    private(set) var size = CGSize.zero
    var active = false { didSet { sink.set(active: active) } }
    var onChange: () -> Void = {}
    private let sink: Sink, sound: Sound
    private var timer: DispatchSourceTimer?
    private var pool: CVPixelBufferPool?, count = 0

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
    let about = "made up"

    private func draw() {
        let wide = count / 720 % 2 == 1, now = CGSize(width: 1206, height: 2622)
        if pool == nil {
            let kind = [kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_420YpCbCr8BiPlanarFullRange, kCVPixelBufferWidthKey: Int(now.width), kCVPixelBufferHeightKey: Int(now.height),
                kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary] as [CFString: Any]
            CVPixelBufferPoolCreate(nil, nil, kind as CFDictionary, &pool)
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
        // As iOS does it: the picture keeps its shape, and says that it lies on its side.
        let seen = sink.push(picture, CACurrentMediaTime(), wide ? ._90 : ._0)
        DispatchQueue.main.async { if seen != self.size { self.size = seen; self.onChange() } }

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
