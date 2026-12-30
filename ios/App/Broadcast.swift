#if !targetEnvironment(macCatalyst) // The Catalyst viewer test always uses MadeUpScreen.
import AVFoundation
import Darwin

/// Only accept a broadcast while the app is waiting for an explicit system choice.
/// Unlink synchronously on cancel, before a new attempt can reuse the same address.
final class BroadcastListener {
    private let address: String
    private let source: DispatchSourceRead
    private var waiting = true

    init(_ path: String, onConnect: @escaping (Result<BroadcastSocket, Error>) -> Void) throws {
        let server = try BroadcastSocket.open(path, listening: true)
        address = path
        source = DispatchSource.makeReadSource(fileDescriptor: server.fd, queue: .main)
        source.setEventHandler { [weak self] in
            guard let self, self.waiting else { return }
            self.cancel()
            onConnect(Result { try server.acceptOne() })
        }
        source.setCancelHandler { server.stop() }
        source.resume()
    }

    func cancel() {
        guard waiting else { return }
        waiting = false
        source.cancel()
        unlink(address)
    }

    deinit { cancel() }
}

/// ReplayKit runs in another process. Only a local socket is placed in the app group.
/// Neither pictures nor sound go to disk. Both ends run the same build on the same device.
final class BroadcastSocket: @unchecked Sendable {
    static let group = "group.com.lkjsxc.akebono"

    // AltStore replaces the group in both provisioning profiles and records the result in both plists.
    static func groupName(_ info: [String: Any]) throws -> String {
        guard let groups = info["ALTAppGroups"] as? [String] else { return group }
        guard let name = groups.first(where: { $0 == group || $0.hasPrefix(group + ".") }) else { throw POSIXError(.EACCES) }
        return name
    }

    static func path() throws -> String {
        let name = try groupName(Bundle.main.infoDictionary ?? [:])
        guard let url = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: name) else { throw POSIXError(.EACCES) }
        return url.appendingPathComponent("screen").path
    }

    let fd: Int32

    private init(_ descriptor: Int32) throws {
        guard descriptor >= 0 else { throw Self.error() }
        fd = descriptor
        var yes: Int32 = 1, timeout = timeval(tv_sec: 2, tv_usec: 0)
        guard setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &yes, socklen_t(MemoryLayout<Int32>.size)) == 0,
              setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size)) == 0 else { throw Self.error() }
    }

    deinit { close(fd) }

    // Stops a blocked reader or writer immediately. The descriptor stays alive until that operation returns.
    func stop() { shutdown(fd, SHUT_RDWR) }

    private static func error() -> POSIXError { POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO) }

    static func open(_ path: String, listening: Bool) throws -> BroadcastSocket {
        var address = sockaddr_un()
        let bytes = path.utf8CString
        guard bytes.count <= MemoryLayout.size(ofValue: address.sun_path) else { throw POSIXError(.ENAMETOOLONG) }
        address.sun_family = sa_family_t(AF_UNIX)
        address.sun_len = UInt8(MemoryLayout<sockaddr_un>.size)
        bytes.withUnsafeBytes { raw in withUnsafeMutableBytes(of: &address.sun_path) { $0.copyBytes(from: raw) } }
        let channel = try BroadcastSocket(socket(AF_UNIX, SOCK_STREAM, 0))
        let fd = channel.fd
        try withUnsafePointer(to: &address) { pointer in
            try pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { name in
                let length = socklen_t(MemoryLayout<sockaddr_un>.size)
                if listening {
                    unlink(path) // A previous process may have been killed.
                    guard bind(fd, name, length) == 0 else { throw error() }
                    guard listen(fd, 1) == 0, fcntl(fd, F_SETFL, O_NONBLOCK) != -1 else {
                        let cause = error()
                        unlink(path)
                        throw cause
                    }
                } else {
                    guard connect(fd, name, length) == 0 else { throw error() }
                }
            }
        }
        return channel
    }

    func acceptOne() throws -> BroadcastSocket {
        let channel = try BroadcastSocket(accept(fd, nil, nil))
        guard fcntl(channel.fd, F_SETFL, 0) != -1 else { throw Self.error() }
        return channel
    }

    private func sendBytes(_ base: UnsafeRawPointer, _ count: Int) throws {
        var offset = 0
        while offset < count {
            let n = Darwin.send(fd, base + offset, count - offset, 0)
            if n < 0, errno == EINTR { continue }
            guard n > 0 else { throw Self.error() }
            offset += n
        }
    }

    private func readBytes(_ base: UnsafeMutableRawPointer, _ count: Int) throws {
        var offset = 0
        while offset < count {
            let n = recv(fd, base + offset, count - offset, 0)
            if n < 0, errno == EINTR { continue }
            if n == 0 { throw POSIXError(.ENOTCONN) }
            guard n > 0 else { throw Self.error() }
            offset += n
        }
    }

    // Six native words followed by the planes. A single synchronous write per plane keeps
    // the extension within its memory budget even if the receiving process falls behind.
    private func header(_ a: UInt64, _ b: UInt64, _ c: UInt64, _ d: UInt64, _ e: UInt64, _ f: UInt64) throws {
        try [a, b, c, d, e, f].withUnsafeBytes { try sendBytes($0.baseAddress!, $0.count) }
    }

    private static func supported(_ type: OSType) -> Bool {
        type == kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange || type == kCVPixelFormatType_420YpCbCr8BiPlanarFullRange ||
        type == kCVPixelFormatType_32BGRA
    }

    func send(_ picture: CVPixelBuffer, seconds: Double, orientation: UInt32) throws {
        let type = CVPixelBufferGetPixelFormatType(picture)
        guard Self.supported(type) else { throw POSIXError(.ENOTSUP) }
        guard CVPixelBufferLockBaseAddress(picture, .readOnly) == kCVReturnSuccess else { throw POSIXError(.EIO) }
        defer { CVPixelBufferUnlockBaseAddress(picture, .readOnly) }
        let width = CVPixelBufferGetWidth(picture), height = CVPixelBufferGetHeight(picture)
        try header(UInt64(type), UInt64(width), UInt64(height), UInt64(orientation), seconds.bitPattern, 0)
        try planes(picture) { base, stride, rows in
            try withUnsafeBytes(of: UInt64(stride)) { try sendBytes($0.baseAddress!, $0.count) }
            try sendBytes(base, stride * rows)
        }
    }

    private func planes(_ picture: CVPixelBuffer, _ body: (UnsafeMutableRawPointer, Int, Int) throws -> Void) throws {
        if CVPixelBufferIsPlanar(picture) {
            for i in 0..<CVPixelBufferGetPlaneCount(picture) {
                guard let base = CVPixelBufferGetBaseAddressOfPlane(picture, i) else { throw POSIXError(.EIO) }
                try body(base, CVPixelBufferGetBytesPerRowOfPlane(picture, i), CVPixelBufferGetHeightOfPlane(picture, i))
            }
        } else {
            guard let base = CVPixelBufferGetBaseAddress(picture) else { throw POSIXError(.EIO) }
            try body(base, CVPixelBufferGetBytesPerRow(picture), CVPixelBufferGetHeight(picture))
        }
    }

    func send(_ audio: AVAudioPCMBuffer) throws {
        let format = audio.format
        guard audio.frameLength > 0, format.commonFormat != .otherFormat else { return }
        try header(0, UInt64(format.commonFormat.rawValue), format.sampleRate.bitPattern, UInt64(format.channelCount),
                   format.isInterleaved ? 1 : 0, UInt64(audio.frameLength))
        for buffer in UnsafeMutableAudioBufferListPointer(audio.mutableAudioBufferList) {
            guard let data = buffer.mData else { throw POSIXError(.EIO) }
            try sendBytes(data, Int(buffer.mDataByteSize))
        }
    }

    enum Sample {
        case video(CVPixelBuffer, Double, UInt32)
        case audio(AVAudioPCMBuffer)
    }

    func receive() throws -> Sample {
        var fields = [UInt64](repeating: 0, count: 6)
        try fields.withUnsafeMutableBytes { try readBytes($0.baseAddress!, $0.count) }
        if fields[0] == 0 {
            let rate = Double(bitPattern: fields[2])
            guard let kind = AVAudioCommonFormat(rawValue: UInt(fields[1])), kind != .otherFormat,
                  (8000...192000).contains(rate), (1...2).contains(fields[3]), (1...65536).contains(fields[5]),
                  let format = AVAudioFormat(commonFormat: kind, sampleRate: rate, channels: UInt32(fields[3]), interleaved: fields[4] == 1),
                  let audio = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: UInt32(fields[5])) else { throw POSIXError(.EINVAL) }
            audio.frameLength = UInt32(fields[5])
            for buffer in UnsafeMutableAudioBufferListPointer(audio.mutableAudioBufferList) {
                guard let data = buffer.mData else { throw POSIXError(.EIO) }
                try readBytes(data, Int(buffer.mDataByteSize))
            }
            return .audio(audio)
        }
        let seconds = Double(bitPattern: fields[4])
        guard let type = OSType(exactly: fields[0]), Self.supported(type), (1...8192).contains(fields[1]), (1...8192).contains(fields[2]),
              fields[1] * fields[2] <= 16_777_216, let orientation = UInt32(exactly: fields[3]),
              seconds.isFinite, seconds >= 0, seconds < 1e9 else { throw POSIXError(.EINVAL) }
        let width = Int(fields[1]), height = Int(fields[2])
        var made: CVPixelBuffer?
        let attributes = [kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary] as CFDictionary
        guard CVPixelBufferCreate(nil, width, height, type, attributes, &made) == kCVReturnSuccess, let picture = made,
              CVPixelBufferLockBaseAddress(picture, []) == kCVReturnSuccess else { throw POSIXError(.ENOMEM) }
        defer { CVPixelBufferUnlockBaseAddress(picture, []) }
        try planes(picture) { base, stride, rows in
            var sent: UInt64 = 0
            try withUnsafeMutableBytes(of: &sent) { try readBytes($0.baseAddress!, $0.count) }
            guard sent >= width * (type == kCVPixelFormatType_32BGRA ? 4 : 1), sent <= 65536 else { throw POSIXError(.EINVAL) }
            if sent == stride {
                try readBytes(base, stride * rows)
            } else {
                // ReplayKit and Core Video can align rows differently.
                var line = [UInt8](repeating: 0, count: Int(sent))
                try line.withUnsafeMutableBytes { bytes in
                    for row in 0..<rows {
                        try readBytes(bytes.baseAddress!, bytes.count)
                        memcpy(base + row * stride, bytes.baseAddress!, min(stride, bytes.count))
                    }
                }
            }
        }
        return .video(picture, seconds, orientation)
    }
}
#endif
