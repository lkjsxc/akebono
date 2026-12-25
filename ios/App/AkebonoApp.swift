import SwiftUI

@main
struct AkebonoApp: App {
    @StateObject private var host = Host()
    @Environment(\.scenePhase) private var phase
    var body: some Scene {
        WindowGroup { MainView().environmentObject(host).preferredColorScheme(.light).tint(.link) }
            .onChange(of: phase) { _, now in if now == .active { host.awake() } }
    }
}
