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
