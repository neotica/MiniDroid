import AppKit
import MiniDroidCore
import SwiftUI
import UniformTypeIdentifiers

/// Unified macOS Hub window listing all 16 NeoticaOS, MiniDroid, and MiniWear flavors
/// with on-demand ROM downloading, automatic NeoticaOS OTA checks, local tarball importing, and multi-window launching.
struct HubView: View {
    @ObservedObject var romManager = RomManager.shared
    @ObservedObject var registry = EmulatorRegistry.shared
    @Environment(\.openWindow) private var openWindow

    @State private var selectedFlavorId: String? = "neoticaFroyo"
    @State private var confirmWipeFlavor: GuestFlavorSpec? = nil

    private var allFlavors: [GuestFlavorSpec] {
        FlavorCatalog.shared.all
    }

    private var neoticaFlavors: [GuestFlavorSpec] {
        allFlavors.filter { $0.category.name == "NEOTICA_OS" }
    }

    private var desktopExclusiveFlavors: [GuestFlavorSpec] {
        allFlavors.filter { $0.desktopOnly }
    }

    private var phoneTabletFlavors: [GuestFlavorSpec] {
        allFlavors.filter { $0.category.name == "PHONE_TABLET" && !$0.desktopOnly }
    }

    private var wearFlavors: [GuestFlavorSpec] {
        allFlavors.filter { $0.category.name == "WEAR" && !$0.desktopOnly }
    }

    private var selectedSpec: GuestFlavorSpec? {
        allFlavors.first { $0.id == selectedFlavorId } ?? allFlavors.first
    }

    var body: some View {
        NavigationSplitView {
            List(selection: $selectedFlavorId) {
                Section("NeoticaOS Custom Firmware") {
                    ForEach(neoticaFlavors, id: \.id) { spec in
                        sidebarRow(for: spec)
                    }
                }
                if !desktopExclusiveFlavors.isEmpty {
                    Section("Desktop Exclusives") {
                        ForEach(desktopExclusiveFlavors, id: \.id) { spec in
                            sidebarRow(for: spec)
                        }
                    }
                }
                Section("Phones & Tablets") {
                    ForEach(phoneTabletFlavors, id: \.id) { spec in
                        sidebarRow(for: spec)
                    }
                }
                Section("Wear OS / Smartwatches") {
                    ForEach(wearFlavors, id: \.id) { spec in
                        sidebarRow(for: spec)
                    }
                }
            }
            .listStyle(.sidebar)
            .navigationSplitViewColumnWidth(min: 220, ideal: 250, max: 300)
        } detail: {
            if let spec = selectedSpec {
                detailView(for: spec)
            } else {
                ContentUnavailableView(
                    "Select a Device",
                    systemImage: "iphone",
                    description: Text("Choose a NeoticaOS or classic Android flavor from the sidebar.")
                )
            }
        }
        .frame(minWidth: 740, minHeight: 520)
        .task {
            await romManager.checkNeoticaUpdates()
        }
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                Button {
                    Task { await romManager.checkNeoticaUpdates() }
                } label: {
                    if romManager.isCheckingUpdates {
                        ProgressView()
                            .controlSize(.small)
                    } else {
                        Label("Check Firmware Updates", systemImage: "arrow.clockwise")
                    }
                }
                .disabled(romManager.isCheckingUpdates)
                .help("Check GitHub Releases for newer NeoticaOS firmware")

                Button {
                    NSWorkspace.shared.open(romManager.baseDir)
                } label: {
                    Label("Open Storage Folder", systemImage: "folder")
                }
                .help("Open ~/Library/Application Support/MiniDroid")
            }
        }
        .alert("Wipe /data for \(confirmWipeFlavor?.title ?? "")?", isPresented: Binding(
            get: { confirmWipeFlavor != nil },
            set: { if !$0 { confirmWipeFlavor = nil } }
        )) {
            Button("Wipe Data", role: .destructive) {
                if let spec = confirmWipeFlavor {
                    registry.controllers[spec.id]?.stop()
                    try? romManager.wipeInstanceData(for: spec.id)
                }
                confirmWipeFlavor = nil
            }
            Button("Cancel", role: .cancel) {
                confirmWipeFlavor = nil
            }
        } message: {
            Text("This resets userdata.img and cache.img to a fresh first boot while keeping the downloaded ROM image.")
        }
    }

    private func sidebarRow(for spec: GuestFlavorSpec) -> some View {
        let isInstalled = romManager.installedFingerprints[spec.id] != nil
        let isRunning = registry.isRunning(spec.id)
        let isBusy = romManager.busyFlavors[spec.id] != nil
        let hasUpdate = romManager.availableNeoticaUpdates[spec.id] != nil

        return HStack(spacing: 10) {
            Text(spec.emoji)
                .font(.title3)
            VStack(alignment: .leading, spacing: 2) {
                Text(spec.title)
                    .font(.body.weight(.medium))
                Text(spec.codename)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            Spacer()
            if hasUpdate && !isBusy {
                Image(systemName: "arrow.up.circle.fill")
                    .foregroundStyle(Color(hex: spec.accentColorHex))
                    .font(.caption)
                    .help("New NeoticaOS firmware available")
            }
            if isRunning {
                Circle()
                    .fill(Color.green)
                    .frame(width: 8, height: 8)
            } else if isBusy {
                ProgressView()
                    .controlSize(.small)
            } else if isInstalled {
                Image(systemName: "checkmark.circle.fill")
                    .foregroundStyle(.secondary)
                    .font(.caption)
            }
        }
        .tag(spec.id)
    }

    private func detailView(for spec: GuestFlavorSpec) -> some View {
        let installedFp = romManager.installedFingerprints[spec.id]
        let isInstalled = installedFp != nil
        let isRunning = registry.isRunning(spec.id)
        let busyMsg = romManager.busyFlavors[spec.id]
        let availableUpdateTag = romManager.availableNeoticaUpdates[spec.id]

        return ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                HStack(spacing: 16) {
                    ZStack {
                        RoundedRectangle(cornerRadius: 16)
                            .fill(Color(hex: spec.accentColorHex).opacity(0.22))
                            .frame(width: 68, height: 68)
                        Text(spec.emoji)
                            .font(.system(size: 34))
                    }

                    VStack(alignment: .leading, spacing: 4) {
                        HStack(spacing: 8) {
                            Text(spec.title)
                                .font(.largeTitle.bold())
                            if spec.desktopOnly {
                                Text("Desktop Only")
                                    .font(.caption.weight(.semibold))
                                    .padding(.horizontal, 8)
                                    .padding(.vertical, 3)
                                    .background(Color.accentColor.opacity(0.18), in: Capsule())
                                    .foregroundStyle(Color.accentColor)
                            }
                            if isRunning {
                                Text("Running")
                                    .font(.caption.weight(.semibold))
                                    .padding(.horizontal, 8)
                                    .padding(.vertical, 3)
                                    .background(Color.green.opacity(0.2), in: Capsule())
                                    .foregroundStyle(.green)
                            }
                        }
                        Text("\(spec.osName) \u{2022} \(spec.codename) (API \(spec.apiLevel))")
                            .font(.title3)
                            .foregroundStyle(.secondary)
                        Text(spec.displaySummary)
                            .font(.callout)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                }

                if let err = romManager.lastError {
                    HStack(spacing: 8) {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .foregroundStyle(.orange)
                        Text(err)
                            .font(.callout)
                    }
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Color.orange.opacity(0.12), in: RoundedRectangle(cornerRadius: 10))
                }

                if let updateTag = availableUpdateTag, busyMsg == nil {
                    let nextVer = MacosRomMetadata.shared.displayNeoticaVersion(tagOrFingerprint: updateTag)
                    let curVer = MacosRomMetadata.shared.displayNeoticaVersion(tagOrFingerprint: installedFp)
                    HStack(spacing: 12) {
                        Image(systemName: "arrow.up.circle.fill")
                            .font(.title2)
                            .foregroundStyle(Color(hex: spec.accentColorHex))
                        VStack(alignment: .leading, spacing: 2) {
                            Text("NeoticaOS \(nextVer) Available")
                                .font(.headline)
                            Text("Installed: \(curVer) \u{2022} Your /data and virtual SD card are preserved.")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        Button {
                            registry.controllers[spec.id]?.stop()
                            Task { await romManager.downloadRom(for: spec) }
                        } label: {
                            Label("Update to \(nextVer)", systemImage: "arrow.down.circle.fill")
                        }
                        .buttonStyle(.borderedProminent)
                    }
                    .padding(14)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Color(hex: spec.accentColorHex).opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
                }

                if let busyMsg {
                    HStack(spacing: 12) {
                        ProgressView()
                        Text(busyMsg)
                            .font(.callout)
                    }
                    .padding(14)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Color(nsColor: .controlBackgroundColor), in: RoundedRectangle(cornerRadius: 10))
                }

                // Primary Action Row
                HStack(spacing: 12) {
                    if isInstalled {
                        Button {
                            openWindow(id: "emulator", value: spec.id)
                        } label: {
                            Label(
                                isRunning ? "Open Window" : "Launch \(spec.title)",
                                systemImage: isRunning ? "macwindow" : "play.fill"
                            )
                            .frame(minWidth: 160)
                        }
                        .buttonStyle(.borderedProminent)
                        .controlSize(.large)

                        if isRunning {
                            Button(role: .destructive) {
                                registry.controllers[spec.id]?.stop()
                            } label: {
                                Label("Stop", systemImage: "stop.fill")
                            }
                            .controlSize(.large)
                        }

                        Button {
                            registry.controllers[spec.id]?.stop()
                            Task { await romManager.downloadRom(for: spec) }
                        } label: {
                            Label("Update ROM", systemImage: "arrow.down.circle")
                        }
                        .disabled(busyMsg != nil)
                        .controlSize(.large)
                    } else {
                        Button {
                            Task { await romManager.downloadRom(for: spec) }
                        } label: {
                            Label("Download Firmware", systemImage: "arrow.down.circle.fill")
                                .frame(minWidth: 180)
                        }
                        .buttonStyle(.borderedProminent)
                        .controlSize(.large)
                        .disabled(busyMsg != nil)
                    }

                    Button {
                        pickLocalFirmware(for: spec)
                    } label: {
                        Label("Import Local .tar.gz / Folder...", systemImage: "tray.and.arrow.down")
                    }
                    .disabled(busyMsg != nil)
                    .controlSize(.large)
                }

                Divider()

                // Technical Specs & Instance Tools
                VStack(alignment: .leading, spacing: 10) {
                    Text("Virtual Hardware & Storage")
                        .font(.headline)

                    Grid(alignment: .leading, horizontalSpacing: 20, verticalSpacing: 8) {
                        GridRow {
                            Text("Firmware Status").foregroundStyle(.secondary)
                            Text(installedFp ?? "Not downloaded")
                                .font(.system(.body, design: .monospaced))
                        }
                        GridRow {
                            Text("CPU / RAM").foregroundStyle(.secondary)
                            Text("\(spec.cpu) / \(spec.ramMb) MB")
                        }
                        GridRow {
                            Text("Display").foregroundStyle(.secondary)
                            Text("\(spec.width)\u{00D7}\(spec.height) @ \(spec.lcdDensity) dpi\(spec.isCircular ? " (Round)" : "")")
                        }
                        GridRow {
                            Text("Local Ports").foregroundStyle(.secondary)
                            Text("VNC :\(spec.vncDisplay) (\(spec.vncPort)) \u{2022} ADB \(spec.adbPort) \u{2022} QEMUD \(spec.qemudPort)")
                                .font(.system(.callout, design: .monospaced))
                        }
                    }

                    if isInstalled {
                        HStack(spacing: 12) {
                            Button("Wipe /data") {
                                confirmWipeFlavor = spec
                            }
                            Button("Reveal Instance Folder") {
                                let dir = romManager.instanceDirectory(for: spec.id)
                                try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                                NSWorkspace.shared.open(dir)
                            }
                            Button("Remove ROM", role: .destructive) {
                                registry.controllers[spec.id]?.stop()
                                try? romManager.deleteInstalledRom(for: spec.id)
                            }
                        }
                        .padding(.top, 8)
                    }
                }
                .padding(16)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(Color(nsColor: .controlBackgroundColor), in: RoundedRectangle(cornerRadius: 12))
            }
            .padding(24)
        }
    }

    private func pickLocalFirmware(for spec: GuestFlavorSpec) {
        let panel = NSOpenPanel()
        panel.title = "Import Firmware (.tar.gz, .zip, or Extracted Folder) for \(spec.title)"
        panel.canChooseFiles = true
        panel.canChooseDirectories = true
        panel.allowsMultipleSelection = false
        panel.allowedContentTypes = [.gzip, .zip, .folder]
        if panel.runModal() == .OK, let url = panel.url {
            Task {
                await romManager.importLocalFirmware(from: url, for: spec)
            }
        }
    }
}

private extension Color {
    init(hex: String) {
        let clean = hex.trimmingCharacters(in: CharacterSet.alphanumerics.inverted)
        var int: UInt64 = 0
        Scanner(string: clean).scanHexInt64(&int)
        let r = Double((int >> 16) & 0xFF) / 255.0
        let g = Double((int >> 8) & 0xFF) / 255.0
        let b = Double(int & 0xFF) / 255.0
        self.init(red: r, green: g, blue: b)
    }
}
