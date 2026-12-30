// swift-tools-version: 6.0
// Only for the tests: what needs neither a screen nor WebRTC, tested on the Mac itself with "swift test". Testing in the simulator froze GitHub's machines.
// The app is built by akebono.xcodeproj.
import PackageDescription

let package = Package(
    name: "akebono", platforms: [.macOS(.v15)],
    targets: [
        .target(name: "akebono", path: "App", exclude: ["en.lproj", "ja.lproj", "Assets.xcassets"], sources: ["Protocol.swift", "Identity.swift", "Room.swift", "Nostr.swift", "OwnRelay.swift", "Codecs.swift", "Speed.swift", "Ceiling.swift", "Picture.swift", "CaptureStart.swift", "Broadcast.swift"],
            swiftSettings: [.enableUpcomingFeature("BareSlashRegexLiterals")]), // As Xcode has it.
        .testTarget(name: "Tests", dependencies: ["akebono"], path: "Tests"),
    ],
    swiftLanguageModes: [.v5]
)
