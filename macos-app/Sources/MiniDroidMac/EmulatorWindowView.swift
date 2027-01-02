import AppKit
import MiniDroidCore
import SwiftUI
import UniformTypeIdentifiers

/// Native macOS emulator window with toolbar controls, interactive device skin selector,
/// screen-off handling, APK installer, screenshots, and collapsible live Logcat pane.
struct EmulatorWindowView: View {
    let flavorId: String

    @StateObject private var registry = EmulatorRegistry.shared
    @StateObject private var romManager = RomManager.shared

    var body: some View {
        if let spec = FlavorCatalog.shared.findById(id: flavorId) {
            EmulatorSessionContent(controller: registry.controller(for: spec))
        } else {
            ContentUnavailableView(
                "Unknown Flavor",
                systemImage: "exclamationmark.triangle",
                description: Text("Flavor '\(flavorId)' was not found in the catalog.")
            )
            .frame(minWidth: 420, minHeight: 540)
        }
    }
}

private struct EmulatorSessionContent: View {
    @ObservedObject var controller: EmulatorController
    @State private var logcatFilter: String = ""

    var body: some View {
        HStack(spacing: 0) {
            ZStack(alignment: .bottom) {
                EmulatorCanvasView(controller: controller)
                    .frame(minWidth: 380, minHeight: 580)

                if let toast = controller.toastMessage {
                    Text(toast)
                        .font(.callout)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .background(.ultraThinMaterial, in: Capsule())
                        .overlay(Capsule().stroke(Color.white.opacity(0.18), lineWidth: 1))
                        .padding(.bottom, 16)
                        .transition(.opacity)
                }
            }

            if controller.showLogcat {
                Divider()
                logcatPane
                    .frame(minWidth: 360, idealWidth: 420, maxWidth: 560)
            }
        }
        .navigationTitle(controller.spec.title)
        .navigationSubtitle(controller.statusText)
        .toolbar {
            ToolbarItemGroup(placement: .navigation) {
                Button {
                    if controller.isRunning {
                        controller.stop()
                    } else {
                        controller.start()
                    }
                } label: {
                    Label(
                        controller.isRunning ? "Stop" : "Start",
                        systemImage: controller.isRunning ? "stop.fill" : "play.fill"
                    )
                }
                .help(controller.isRunning ? "Stop VM" : "Start VM")

                Button {
                    controller.restart()
                } label: {
                    Label("Restart", systemImage: "arrow.clockwise")
                }
                .disabled(!controller.isRunning)
                .help("Restart VM")
            }

            ToolbarItemGroup(placement: .primaryAction) {
                if !controller.selectedSkin.hasBuiltInNavKeys {
                    Button { controller.tapBack() } label: {
                        Label("Back", systemImage: "chevron.backward")
                    }.help("Back (Esc)")

                    Button { controller.tapHome() } label: {
                        Label("Home", systemImage: "house")
                    }.help("Home")

                    Button { controller.tapMenu() } label: {
                        Label("Menu", systemImage: "line.3.horizontal")
                    }.help("Menu")
                }

                Button { controller.tapLockPower() } label: {
                    Label("Lock / Power", systemImage: "lock.fill")
                }.help("Lock / Wake Device")

                if controller.availableSkins.count > 1 {
                    Menu {
                        ForEach(controller.availableSkins, id: \.id) { skin in
                            Button {
                                controller.setSkin(skin)
                            } label: {
                                if skin.id == controller.selectedSkin.id {
                                    Label(skin.displayName, systemImage: "checkmark")
                                } else {
                                    Text(skin.displayName)
                                }
                            }
                        }
                    } label: {
                        Label("Skin", systemImage: "iphone")
                    }
                    .help("Device Skin")
                }

                Button { controller.toggleLandscape() } label: {
                    Label("Rotate", systemImage: "rotate.right")
                }.help("Toggle Orientation")

                Button { controller.toggleMute() } label: {
                    Label(
                        controller.isMuted ? "Unmute" : "Mute",
                        systemImage: controller.isMuted ? "speaker.slash.fill" : "speaker.wave.2.fill"
                    )
                }.help("Toggle Guest Audio")

                Button { controller.saveScreenshot() } label: {
                    Label("Screenshot", systemImage: "camera")
                }.help("Save PNG Screenshot to Pictures/MiniDroid")

                Button { pickAndInstallApk() } label: {
                    Label("Install APK", systemImage: "square.and.arrow.down")
                }
                .disabled(!controller.isRunning)
                .help("Install .apk via ADB (or drag & drop onto window)")

                Menu {
                    Text(controller.hostAdbStatus.summary)
                    Divider()
                    Toggle("Auto-connect ADB to Android Studio", isOn: Binding(
                        get: { controller.adbAutoConnectEnabled },
                        set: { controller.setAdbAutoConnectEnabled($0) }
                    ))
                    Button("Reconnect ADB Now") {
                        controller.reconnectHostAdbBridge()
                    }
                    .disabled(!controller.isRunning || !controller.adbAutoConnectEnabled)
                    Button("Copy adb connect Command") {
                        controller.copyAdbConnectCommand()
                    }
                    Divider()
                    Text("ADB endpoint: 127.0.0.1:\(controller.spec.adbPort)")
                } label: {
                    Label("ADB", systemImage: controller.hostAdbStatus.systemImageName)
                }
                .help(controller.hostAdbStatus.summary)

                Button { controller.toggleLogcat() } label: {
                    Label("Logcat", systemImage: "terminal")
                }
                .help("Toggle Live Logcat")
            }
        }
        .onAppear {
            if !controller.isRunning {
                controller.start()
            }
        }
        .onDisappear {
            controller.stop()
        }
    }

    private var filteredLogcat: [String] {
        let q = logcatFilter.trimmingCharacters(in: .whitespacesAndNewlines)
        if q.isEmpty { return controller.logcatLines }
        return controller.logcatLines.filter { $0.localizedCaseInsensitiveContains(q) }
    }

    private var logcatPane: some View {
        VStack(spacing: 0) {
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass")
                    .foregroundStyle(.secondary)
                TextField("Filter logcat...", text: $logcatFilter)
                    .textFieldStyle(.plain)
                Button("Clear") {
                    controller.logcatLines.removeAll()
                }
                .buttonStyle(.borderless)
                Button("Copy") {
                    let joined = filteredLogcat.joined(separator: "\n")
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(joined, forType: .string)
                    controller.showToast("Copied logcat to clipboard")
                }
                .buttonStyle(.borderless)
            }
            .padding(8)
            .background(Color(nsColor: .controlBackgroundColor))

            Divider()

            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 2) {
                        ForEach(Array(filteredLogcat.enumerated()), id: \.offset) { idx, line in
                            Text(line)
                                .font(.system(size: 11, design: .monospaced))
                                .foregroundStyle(logColor(for: line))
                                .textSelection(.enabled)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .id(idx)
                        }
                    }
                    .padding(8)
                }
                .background(Color(red: 0.07, green: 0.08, blue: 0.09))
                .onChange(of: controller.logcatLines.count) { _, _ in
                    if let last = filteredLogcat.indices.last {
                        proxy.scrollTo(last, anchor: .bottom)
                    }
                }
            }
        }
    }

    private func logColor(for line: String) -> Color {
        if line.contains(" E/") || line.hasPrefix("E/") || line.contains("FATAL") {
            return .red
        } else if line.contains(" W/") || line.hasPrefix("W/") {
            return .orange
        } else if line.contains(" I/") || line.hasPrefix("I/") {
            return .green
        }
        return .primary
    }

    private func pickAndInstallApk() {
        let panel = NSOpenPanel()
        panel.title = "Select APK to Install on \(controller.spec.title)"
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.allowsMultipleSelection = false
        if let apkType = UTType(filenameExtension: "apk") {
            panel.allowedContentTypes = [apkType]
        }
        if panel.runModal() == .OK, let url = panel.url {
            controller.installApk(at: url)
        }
    }
}
