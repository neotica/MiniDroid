import AppKit
import SwiftUI

final class AppLifecycleDelegate: NSObject, NSApplicationDelegate {
    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.regular)
        NSApp.activate(ignoringOtherApps: true)
    }

    func applicationWillTerminate(_ notification: Notification) {
        MainActor.assumeIsolated {
            EmulatorRegistry.shared.stopAll()
        }
    }
}

@main
struct MiniDroidMacApp: App {
    @NSApplicationDelegateAdaptor(AppLifecycleDelegate.self) var appDelegate

    var body: some Scene {
        WindowGroup("MiniDroid") {
            HubView()
        }
        .defaultSize(width: 880, height: 600)

        WindowGroup("MiniDroid Emulator", id: "emulator", for: String.self) { $flavorId in
            if let flavorId {
                EmulatorWindowView(flavorId: flavorId)
            } else {
                Text("No device selected")
            }
        }
        .defaultSize(width: 440, height: 760)
    }
}
