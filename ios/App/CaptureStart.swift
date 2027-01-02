import Foundation

/// The picker has no presentation callback. Give the person time to decide, then give each asynchronous
/// step a fresh deadline. The stream can send a picture before its start completion arrives.
enum CaptureStart: String {
    case picker, broadcast, stream, firstPicture, sharing

    var seconds: Int? {
        switch self {
        case .picker: 30
        case .broadcast: 60
        case .stream, .firstPicture: 10
        case .sharing: nil
        }
    }

    mutating func started(hasPicture: Bool) {
        self = hasPicture ? .sharing : .firstPicture
    }

    func timeout(waitingFor step: Self) -> CaptureFailure? {
        guard self == step, seconds != nil else { return nil }
        return CaptureFailure(rawValue, POSIXError(.ETIMEDOUT), source: "deadline")
    }
}

/// One per capture. The system stream and the broadcast reader run off the main queue.
/// Hold the lock through delivery so Stop also waits for any buffer already in flight.
final class CaptureAudio: @unchecked Sendable {
    private let lock = NSLock()
    private weak var source: AnyObject?

    func select(_ source: AnyObject?) {
        lock.withLock { self.source = source }
    }

    func receive(from source: AnyObject, _ deliver: () -> Void) {
        lock.withLock {
            if self.source === source { deliver() }
        }
    }
}

struct CaptureFailure {
    let stage: String
    let error: NSError?
    let source: String

    init(_ stage: String, _ error: Error? = nil, source: String = "system") {
        self.source = source
        self.stage = stage
        self.error = error as NSError?
    }

    /// A capture can fail before the first connection. Keep it separately, without the error's userInfo.
    func measurement(info: [String: Any]) -> JSON {
        var row: JSON = ["at": Int(Date().timeIntervalSince1970 * 1000), "stage": stage, "source": source,
            "akebono": info["CFBundleShortVersionString"] as? String ?? "",
            "usageDescription": !(info["NSScreenCaptureUsageDescription"] as? String ?? "").isEmpty,
            "background": (info["UIBackgroundModes"] as? [String])?.contains("screen-capture") == true]
        if let error {
            row["domain"] = error.domain
            row["code"] = error.code
            row["description"] = error.localizedDescription
        }
        return row
    }
}

/// Keep both clocks when the broadcast button follows an unanswered in-app picker.
struct CaptureAttempt {
    enum Method: String { case display, broadcast }
    let method: Method
    let start: Double
    var details: JSON

    init(_ method: Method, now: Double = ProcessInfo.processInfo.systemUptime) {
        self.method = method
        start = now
        details = ["method": method.rawValue, "at": Int(Date().timeIntervalSince1970 * 1000)]
    }

    func elapsed(_ now: Double = ProcessInfo.processInfo.systemUptime) -> Int {
        Int(((now - start) * 1000).rounded())
    }

    func mayOfferBroadcast(_ failure: CaptureFailure, foreground: Bool, unsupported: Bool = false) -> Bool {
        guard method == .display, foreground, failure.stage == "picker" else { return false }
        return unsupported || failure.source == "deadline" ||
            (failure.error?.domain == NSPOSIXErrorDomain && failure.error?.code == Int(ETIMEDOUT))
    }

    func result(_ failure: CaptureFailure? = nil, now: Double = ProcessInfo.processInfo.systemUptime) -> JSON {
        var row = details
        row["elapsedMs"] = elapsed(now)
        row["stage"] = failure?.stage ?? "sharing"
        row["source"] = failure?.source
        row["domain"] = failure?.error?.domain
        row["code"] = failure?.error?.code
        return row
    }
}
