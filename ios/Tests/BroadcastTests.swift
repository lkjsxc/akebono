import AVFoundation
import XCTest
@testable import akebono

final class BroadcastTests: XCTestCase {
    func testGroupAfterSigning() throws {
        let original = BroadcastSocket.group, signed = original + ".EXAMPLETEAM"
        XCTAssertEqual(try BroadcastSocket.groupName([:]), original)
        XCTAssertEqual(try BroadcastSocket.groupName(["ALTAppGroups": ["group.another", signed]]), signed)
        XCTAssertThrowsError(try BroadcastSocket.groupName(["ALTAppGroups": [original + "2.EXAMPLETEAM"]]))
        XCTAssertThrowsError(try BroadcastSocket.groupName(["ALTAppGroups": []]))
        XCTAssertThrowsError(try BroadcastSocket.open(String(repeating: "x", count: 110), listening: true))
    }

    private func sockets() throws -> (BroadcastSocket, BroadcastSocket) {
        let path = NSTemporaryDirectory() + "ake-" + String(UUID().uuidString.prefix(8))
        let server = try BroadcastSocket.open(path, listening: true)
        defer { unlink(path) }
        let sender = try BroadcastSocket.open(path, listening: false)
        return (sender, try server.acceptOne())
    }

    func testCancelBeforeBroadcastAndUseSameAddressAgain() throws {
        let path = NSTemporaryDirectory() + "ake-" + String(UUID().uuidString.prefix(8))
        let first = try BroadcastListener(path) { _ in XCTFail("cancelled listener accepted a broadcast") }
        first.cancel()
        XCTAssertThrowsError(try BroadcastSocket.open(path, listening: false))
        let accepted = expectation(description: "only the next attempt accepts the broadcast")
        let second = try BroadcastListener(path) { result in
            if case .failure(let error) = result { XCTFail("accept failed: \(error)") }
            accepted.fulfill()
        }
        first.cancel() // Must not unlink the new socket.
        let peer = try BroadcastSocket.open(path, listening: false)
        wait(for: [accepted], timeout: 5)
        XCTAssertThrowsError(try BroadcastSocket.open(path, listening: false))
        second.cancel()
        peer.stop()
    }

    func testBroadcastPictureAndOrientation() throws {
        let (sender, receiver) = try sockets()
        for type in [kCVPixelFormatType_420YpCbCr8BiPlanarFullRange, kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange, kCVPixelFormatType_32BGRA] {
            var made: CVPixelBuffer?
            let attributes = [kCVPixelBufferBytesPerRowAlignmentKey: 512] as CFDictionary
            XCTAssertEqual(CVPixelBufferCreate(nil, 642, 358, type, attributes, &made), kCVReturnSuccess)
            let picture = try XCTUnwrap(made)
            CVPixelBufferLockBaseAddress(picture, [])
            if type == kCVPixelFormatType_32BGRA {
                memset(CVPixelBufferGetBaseAddress(picture)!, 74, CVPixelBufferGetBytesPerRow(picture) * 358)
            } else {
                for i in 0...1 {
                    memset(CVPixelBufferGetBaseAddressOfPlane(picture, i)!, Int32(74 + i),
                           CVPixelBufferGetBytesPerRowOfPlane(picture, i) * CVPixelBufferGetHeightOfPlane(picture, i))
                }
            }
            CVPixelBufferUnlockBaseAddress(picture, [])
            let sent = expectation(description: "wrote an entire picture")
            DispatchQueue.global().async {
                defer { sent.fulfill() }
                do { try sender.send(picture, seconds: 123.5, orientation: 8) }
                catch { XCTFail("send failed: \(error)"); sender.stop() }
            }
            guard case .video(let received, let seconds, let rotation) = try receiver.receive() else { return XCTFail("expected video") }
            wait(for: [sent], timeout: 5)
            XCTAssertEqual(seconds, 123.5)
            XCTAssertEqual(rotation, 8)
            XCTAssertEqual(CVPixelBufferGetPixelFormatType(received), type)
            XCTAssertEqual(CVPixelBufferGetWidth(received), 642)
            XCTAssertEqual(CVPixelBufferGetHeight(received), 358)
            CVPixelBufferLockBaseAddress(received, .readOnly)
            if type == kCVPixelFormatType_32BGRA {
                let index = CVPixelBufferGetBytesPerRow(received) * 357 + 641 * 4
                XCTAssertEqual(CVPixelBufferGetBaseAddress(received)!.load(fromByteOffset: index, as: UInt8.self), 74)
            } else {
                for i in 0...1 {
                    let index = CVPixelBufferGetBytesPerRowOfPlane(received, i) * (CVPixelBufferGetHeightOfPlane(received, i) - 1) + 641
                    XCTAssertEqual(CVPixelBufferGetBaseAddressOfPlane(received, i)!.load(fromByteOffset: index, as: UInt8.self), UInt8(74 + i))
                }
            }
            CVPixelBufferUnlockBaseAddress(received, .readOnly)
        }
    }

    func testBroadcastAudioAndDisconnect() throws {
        let (sender, receiver) = try sockets()
        for interleaved in [true, false] {
            let format = try XCTUnwrap(AVAudioFormat(commonFormat: interleaved ? .pcmFormatInt16 : .pcmFormatFloat32,
                                                     sampleRate: 44100, channels: 2, interleaved: interleaved))
            let input = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 256))
            input.frameLength = 128
            if interleaved { input.int16ChannelData![0][255] = 111 } else { input.floatChannelData![1][127] = 0.25 }
            try sender.send(input)
            guard case .audio(let output) = try receiver.receive() else { return XCTFail("expected audio") }
            XCTAssertEqual(output.format, format)
            XCTAssertEqual(output.frameLength, 128)
            if interleaved { XCTAssertEqual(output.int16ChannelData![0][255], 111) }
            else { XCTAssertEqual(output.floatChannelData![1][127], 0.25) }
        }
        sender.stop()
        XCTAssertThrowsError(try receiver.receive())
    }

    func testRejectTruncatedOrInvalidFrame() throws {
        for header: [UInt64] in [[1], [UInt64(kCVPixelFormatType_32BGRA), 1000000, 10, 1, 0, 0], [0, 1, 0, 2, 0, 48]] {
            let (sender, receiver) = try sockets()
            header.withUnsafeBytes { bytes in XCTAssertEqual(write(sender.fd, bytes.baseAddress!, bytes.count), bytes.count) }
            sender.stop()
            XCTAssertThrowsError(try receiver.receive())
        }
    }
}
