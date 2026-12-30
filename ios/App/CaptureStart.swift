import Foundation

/// The picker has no presentation callback. Give the person time to decide, then give each asynchronous
/// step a fresh deadline. The stream can send a picture before its start completion arrives.
enum CaptureStart: String {
    case picker, stream, firstPicture, sharing

    var seconds: Int? {
        switch self {
        case .picker: 30
        case .stream, .firstPicture: 10
        case .sharing: nil
        }
    }

    mutating func started(hasPicture: Bool) {
        self = hasPicture ? .sharing : .firstPicture
    }

    func timeout(waitingFor step: Self) -> CaptureFailure? {
        guard self == step, seconds != nil else { return nil }
        return CaptureFailure(rawValue, POSIXError(.ETIMEDOUT))
    }
}

struct CaptureFailure {
    let stage: String
    let error: NSError?

    init(_ stage: String, _ error: Error? = nil) {
        self.stage = stage
        self.error = error as NSError?
    }

    /// A capture can fail before the first connection. Keep it separately, without the error's userInfo.
    func measurement(info: [String: Any]) -> JSON {
        var row: JSON = ["at": Int(Date().timeIntervalSince1970 * 1000), "stage": stage,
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
