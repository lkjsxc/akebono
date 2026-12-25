import CoreImage.CIFilterBuiltins
import SwiftUI

/// The colours and pieces of the Android app: paper, ink, and one sun.
extension Color {
    static let paper = Color(red: 0xF4 / 255, green: 0xEF / 255, blue: 0xE6 / 255)
    static let ink = Color(red: 0x1F / 255, green: 0x2A / 255, blue: 0x44 / 255)
    static let soft = Color(red: 0x66 / 255, green: 0x70 / 255, blue: 0x89 / 255)
    static let line = Color(red: 0xDC / 255, green: 0xD4 / 255, blue: 0xC6 / 255)
    static let sun = Color(red: 0xD8 / 255, green: 0x43 / 255, blue: 0x2B / 255)
    /// The sun, dark enough to be read as text.
    static let link = Color(red: 0xB0 / 255, green: 0x30 / 255, blue: 0x18 / 255)
}

/// The state as a sunrise: below the horizon when off, clear of it when someone is here.
struct Sky: View {
    let height: CGFloat
    var body: some View {
        VStack(spacing: 0) {
            Color.clear.overlay(alignment: .bottomLeading) {
                Circle().fill(Color.sun).frame(width: 112, height: 112).offset(x: 24, y: 112 - height * 112)
            }.clipped()
            Rectangle().fill(Color.ink).frame(height: 2)
            Color.clear.frame(height: 42)
        }
        .frame(height: 236)
        .animation(.easeOut(duration: 0.9), value: height)
        .accessibilityHidden(true)
    }
}

struct Pill: ButtonStyle {
    let main: Bool
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(.body, weight: .medium))
            .multilineTextAlignment(.center)
            .foregroundStyle(main ? Color.white : .ink)
            .padding(.horizontal, 20).padding(.vertical, 12)
            .frame(maxWidth: .infinity, minHeight: 54)
            .background { if main { Capsule().fill(Color.ink) } else { Capsule().strokeBorder(Color.soft, lineWidth: 1) } }
            .contentShape(Capsule())
            .opacity(configuration.isPressed ? 0.7 : enabled ? 1 : 0.45)
    }
}

struct LinkButton: View {
    let label: String, run: () -> Void
    var body: some View {
        Button(action: run) { Text(label).font(.system(.callout, weight: .medium)).foregroundStyle(Color.link).frame(minWidth: 44, minHeight: 48).contentShape(Rectangle()) }
            .buttonStyle(.plain)
    }
}

struct Heading: View {
    let text: String
    var body: some View { Text(text).font(.system(.title3, weight: .medium)).foregroundStyle(Color.ink).padding(.top, 36).accessibilityAddTraits(.isHeader) }
}

struct Detail: View {
    let text: String
    var body: some View { Text(text).font(.callout).foregroundStyle(Color.soft).padding(.top, 6).fixedSize(horizontal: false, vertical: true) }
}

struct Row: View {
    let name: String, detail: String, action: String, run: () -> Void
    var body: some View {
        HStack(spacing: 16) {
            VStack(alignment: .leading, spacing: 2) {
                Text(name).font(.body).foregroundStyle(Color.ink)
                Text(detail).font(.subheadline).foregroundStyle(Color.soft)
            }.frame(maxWidth: .infinity, alignment: .leading)
            LinkButton(label: action, run: run).accessibilityLabel("\(action), \(name)")
        }.padding(.vertical, 6)
    }
}

/// A page from below, as tall as what it says.
struct Sheet<Content: View>: View {
    let title: String, about: String
    @ViewBuilder let content: Content
    @State private var height: CGFloat = 320
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Text(title).font(.system(.title2, weight: .medium)).foregroundStyle(Color.ink).accessibilityAddTraits(.isHeader)
                Text(about).font(.callout).foregroundStyle(Color.soft).padding(.top, 8)
                content
            }
            .fixedSize(horizontal: false, vertical: true)
            .padding(EdgeInsets(top: 32, leading: 24, bottom: 16, trailing: 24))
            .frame(maxWidth: .infinity, alignment: .leading)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
        }
        .scrollBounceBehavior(.basedOnSize)
        .background(Color.paper)
        .presentationDetents([.height(height)])
        .presentationBackground(Color.paper)
        .presentationCornerRadius(24)
        .preferredColorScheme(.light)
    }
}

/// Drawn a whole number of pixels to a square, so that a camera reads it easily.
struct Code: View {
    let text: String
    var body: some View {
        if let image { Image(decorative: image, scale: 1).interpolation(.none).resizable().frame(width: 232, height: 232) }
    }
    private var image: CGImage? {
        let code = CIFilter.qrCodeGenerator()
        code.message = Data(text.utf8)
        code.correctionLevel = "L"
        let ink = CIFilter.falseColor()
        ink.inputImage = code.outputImage
        ink.color0 = CIColor(red: 0x1F / 255, green: 0x2A / 255, blue: 0x44 / 255)
        ink.color1 = CIColor(red: 0xF4 / 255, green: 0xEF / 255, blue: 0xE6 / 255)
        return ink.outputImage.flatMap { CIContext().createCGImage($0, from: $0.extent) }
    }
}
