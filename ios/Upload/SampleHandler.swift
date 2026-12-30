import AVFoundation
import ReplayKit

/// The system starts this process only after the person confirms the broadcast.
/// No network or pairing state here. Without a waiting app there is nowhere to send samples.
final class SampleHandler: RPBroadcastSampleHandler {
    private var socket: BroadcastSocket?
    private var closed: DispatchSourceRead?
    private let lock = NSLock()

    override func broadcastStarted(withSetupInfo setupInfo: [String: NSObject]?) {
        do {
            let peer = try BroadcastSocket.open(BroadcastSocket.path(), listening: false)
            // The app sends no bytes. Readability means it went away, even on a still screen.
            let source = DispatchSource.makeReadSource(fileDescriptor: peer.fd, queue: .global())
            source.setEventHandler { [weak self] in self?.finish(CocoaError(.userCancelled)) }
            source.setCancelHandler { peer.stop() }
            lock.withLock { socket = peer; closed = source }
            source.resume()
        } catch { finishBroadcastWithError(error) }
    }

    override func broadcastFinished() { finish(nil) }

    private func finish(_ error: Error?) {
        let source = lock.withLock {
            defer { socket = nil; closed = nil }
            return closed
        }
        guard let source else { return }
        source.cancel()
        if let error { finishBroadcastWithError(error) }
    }

    // ReplayKit serializes its callbacks. Finish each write while the sample is still valid.
    override func processSampleBuffer(_ sample: CMSampleBuffer, with type: RPSampleBufferType) {
        guard let peer = lock.withLock({ socket }), sample.isValid else { return }
        do {
            switch type {
            case .video:
                guard let picture = sample.imageBuffer, sample.presentationTimeStamp.isNumeric else { return }
                let way = CMGetAttachment(sample, key: RPVideoSampleOrientationKey as CFString, attachmentModeOut: nil) as? NSNumber
                try peer.send(picture, seconds: sample.presentationTimeStamp.seconds, orientation: way?.uint32Value ?? 1)
            case .audioApp:
                guard let kind = sample.formatDescription, sample.numSamples > 0 else { return }
                try sample.withAudioBufferList { list, _ in
                    let format = AVAudioFormat(cmAudioFormatDescription: kind)
                    if let audio = AVAudioPCMBuffer(pcmFormat: format, bufferListNoCopy: list.unsafePointer) { try peer.send(audio) }
                }
            default: break // Never forward microphone samples.
            }
        } catch { finish(error) }
    }
}
