import CoreGraphics
import Foundation

enum Picture {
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
}

/// A picture may already be several frame intervals old by the time it arrives.
struct PictureTime {
    let captured: Double
    let arrived: Double

    func repeated(at now: Double) -> Double {
        captured + max(0, now - arrived)
    }

    /// WebRTC may drop a picture that follows the previous one faster than the chosen rate.
    /// Give it two intervals of quiet before retrying, so jitter during motion doesn't trigger repeats.
    func retryDelay(after previous: PictureTime?, fps: Int) -> Double? {
        guard let previous, fps > 0 else { return nil }
        let period = 1 / Double(fps)
        return captured - previous.captured < period ? max(0.05, 2 * period) : nil
    }
}
