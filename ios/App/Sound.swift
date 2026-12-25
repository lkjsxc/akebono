import AVFoundation
import WebRTC

/// Gives WebRTC what the device plays, as ScreenCaptureKit hands it over, in the place of a microphone. It opens no microphone and plays nothing.
final class Sound: NSObject, RTCAudioDevice, @unchecked Sendable {
    private static let rate = 48_000.0
    private let lock = NSLock()
    private var delegate: RTCAudioDeviceDelegate?
    private var recording = false
    private var converter: AVAudioConverter?
    private let format = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: rate, channels: 2, interleaved: true)!
    private var time = 0.0

    var deviceInputSampleRate: Double { Self.rate }
    var inputIOBufferDuration: TimeInterval { 0.01 }
    var inputNumberOfChannels: Int { 2 }
    var inputLatency: TimeInterval { 0 }
    var deviceOutputSampleRate: Double { Self.rate }
    var outputIOBufferDuration: TimeInterval { 0.01 }
    var outputNumberOfChannels: Int { 2 }
    var outputLatency: TimeInterval { 0 }

    var isInitialized: Bool { lock.withLock { delegate != nil } }
    func initialize(with delegate: RTCAudioDeviceDelegate) -> Bool { lock.withLock { self.delegate = delegate }; return true }
    func terminateDevice() -> Bool { lock.withLock { delegate = nil; recording = false }; return true }

    // No viewer sends sound, so there is nothing to play.
    let isPlayoutInitialized = true, isPlaying = false
    func initializePlayout() -> Bool { true }
    func startPlayout() -> Bool { true }
    func stopPlayout() -> Bool { true }

    let isRecordingInitialized = true
    var isRecording: Bool { lock.withLock { recording } }
    func initializeRecording() -> Bool { true }
    func startRecording() -> Bool { lock.withLock { recording = true }; return true }
    func stopRecording() -> Bool { lock.withLock { recording = false }; return true }

    /// Always from the same queue.
    func push(_ sample: CMSampleBuffer) {
        guard let to = lock.withLock({ recording ? delegate : nil }), let kind = sample.formatDescription, sample.numSamples > 0 else { return }
        try? sample.withAudioBufferList { list, _ in
            let given = AVAudioFormat(cmAudioFormatDescription: kind)
            guard let input = AVAudioPCMBuffer(pcmFormat: given, bufferListNoCopy: list.unsafePointer) else { return }
            push(input, to)
        }
    }

    func push(_ input: AVAudioPCMBuffer) { if let to = lock.withLock({ recording ? delegate : nil }) { push(input, to) } }

    private func push(_ input: AVAudioPCMBuffer, _ to: RTCAudioDeviceDelegate) {
        if converter?.inputFormat != input.format { converter = AVAudioConverter(from: input.format, to: format) }
        let room = AVAudioFrameCount(Double(input.frameLength) * Self.rate / input.format.sampleRate) + 32
        guard let converter, let output = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: room) else { return }
        var given = false
        converter.convert(to: output, error: nil) { _, status in
            status.pointee = given ? .noDataNow : .haveData
            defer { given = true }
            return given ? nil : input
        }
        if output.frameLength == 0 { return }
        var flags = AudioUnitRenderActionFlags(), stamp = AudioTimeStamp()
        stamp.mFlags = [.sampleTimeValid, .hostTimeValid]
        stamp.mSampleTime = time
        stamp.mHostTime = mach_absolute_time()
        time += Double(output.frameLength)
        // Through a block, because given the samples directly WebRTC reads one channel's worth of them and loses the other half.
        _ = to.deliverRecordedData(&flags, &stamp, 0, output.frameLength, nil, nil) { _, _, _, _, list, _ in
            let from = output.audioBufferList.pointee.mBuffers, into = list.pointee.mBuffers
            guard let samples = from.mData, let place = into.mData, into.mDataByteSize == output.frameLength * 4 else { return kAudio_ParamError }
            memcpy(place, samples, Int(into.mDataByteSize))
            return noErr
        }
    }
}
