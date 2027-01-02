import AppKit
import CoreGraphics
import Foundation
@preconcurrency import MiniDroidCore

/// Registry of active macOS emulator sessions so multiple flavors can run side-by-side
/// and be cleanly shut down when MiniDroid quits.
@MainActor
final class EmulatorRegistry: ObservableObject {
    static let shared = EmulatorRegistry()

    @Published private(set) var controllers: [String: EmulatorController] = [:]

    func controller(for spec: GuestFlavorSpec) -> EmulatorController {
        if let existing = controllers[spec.id] {
            return existing
        }
        let created = EmulatorController(spec: spec)
        controllers[spec.id] = created
        return created
    }

    func isRunning(_ flavorId: String) -> Bool {
        controllers[flavorId]?.isRunning ?? false
    }

    func stopAll() {
        for ctrl in controllers.values {
            ctrl.stop()
        }
    }
}

/// Bridges KMP MacosEmulatorSession + bundled qemu-system-arm Process + MacAudioSink into SwiftUI.
@MainActor
final class EmulatorController: ObservableObject {
    let spec: GuestFlavorSpec

    @Published var isRunning: Bool = false
    @Published var isScreenOff: Bool = false
    @Published var statusText: String = "Stopped"
    @Published var currentFrame: CGImage? = nil
    @Published var frameSize: CGSize
    @Published var selectedSkin: DeviceSkinSpec
    @Published var isLandscape: Bool = false
    @Published var isMuted: Bool = false
    @Published var showLogcat: Bool = false
    @Published var logcatLines: [String] = []
    @Published var toastMessage: String? = nil
    @Published var adbAutoConnectEnabled: Bool
    @Published var hostAdbStatus: HostAdbBridgeStatus = .off

    private var qemuProcess: Process? = nil
    private var session: MacosEmulatorSession? = nil
    private var listenerAdapter: ListenerAdapter? = nil
    private var logcatAdapter: LogcatAdapter? = nil
    private var hostAdbBridge: HostAdbBridge? = nil
    private let audioSink = MacAudioSink()

    private static let adbAutoConnectDefaultsKey = "adbAutoConnectEnabled"

    var availableSkins: [DeviceSkinSpec] {
        DeviceSkinCatalog.shared.availableForGuest(
            guestWidth: spec.width,
            guestHeight: spec.height,
            isCircular: spec.isCircular
        )
    }

    init(spec: GuestFlavorSpec) {
        self.spec = spec
        self.frameSize = CGSize(width: Int(spec.width), height: Int(spec.height))
        if UserDefaults.standard.object(forKey: Self.adbAutoConnectDefaultsKey) == nil {
            self.adbAutoConnectEnabled = true
        } else {
            self.adbAutoConnectEnabled = UserDefaults.standard.bool(forKey: Self.adbAutoConnectDefaultsKey)
        }
        let savedSkinId = UserDefaults.standard.string(forKey: "skin_\(spec.id)") ?? "none"
        let skin = DeviceSkinCatalog.shared.findById(id: savedSkinId)
        if DeviceSkinCatalog.shared.isCompatibleWithGuest(
            skin: skin,
            guestWidth: spec.width,
            guestHeight: spec.height,
            isCircular: spec.isCircular
        ) {
            self.selectedSkin = skin
        } else {
            self.selectedSkin = DeviceSkinCatalog.shared.findById(id: "none")
        }
    }

    func setSkin(_ skin: DeviceSkinSpec) {
        selectedSkin = skin
        UserDefaults.standard.set(skin.id, forKey: "skin_\(spec.id)")
    }

    func toggleMute() {
        isMuted.toggle()
        audioSink.setMuted(isMuted)
    }

    func toggleLandscape() {
        isLandscape.toggle()
        session?.setLandscape(landscape: isLandscape)
    }

    func start() {
        if isRunning { return }
        guard let rom = RomManager.shared.installedRom(for: spec.id) else {
            statusText = "ROM not installed"
            return
        }
        guard let qemuPath = resolveQemuBinaryPath() else {
            statusText = "Missing bundled qemu-system-arm"
            return
        }

        do {
            let disks = try RomManager.shared.ensureInstanceDisks(for: spec.id, rom: rom)
            let adapter = ListenerAdapter(controller: self, audioSink: audioSink)
            let sess = MacosEmulatorSession(flavor: spec, listener: adapter)
            self.listenerAdapter = adapter
            self.session = sess

            isScreenOff = false
            statusText = "Starting \(spec.osName)..."
            sess.startHostBridges()

            let keymapsDir = resolveKeymapsDirPath()
            let args = sess.buildQemuArgs(
                qemuBinaryPath: qemuPath,
                systemPath: rom.system.path,
                userdataPath: disks.userdata.path,
                cachePath: disks.cache.path,
                sdcardPath: disks.sdcard.path,
                kernelPath: rom.kernel.path,
                initrdPath: rom.ramdisk.path,
                bootLogPath: disks.bootLog.path,
                keymapsDirPath: keymapsDir
            )

            let proc = Process()
            proc.executableURL = URL(fileURLWithPath: args[0])
            proc.arguments = Array(args.dropFirst())
            proc.currentDirectoryURL = disks.instanceDir
            proc.standardOutput = FileHandle.nullDevice
            let qemuLogURL = disks.instanceDir.appendingPathComponent("qemu.log")
            FileManager.default.createFile(atPath: qemuLogURL.path, contents: nil)
            proc.standardError = (try? FileHandle(forWritingTo: qemuLogURL)) ?? FileHandle.nullDevice
            proc.terminationHandler = { [weak self] finishedProc in
                let code = finishedProc.terminationStatus
                DispatchQueue.main.async {
                    guard let self else { return }
                    if self.qemuProcess === finishedProc {
                        self.qemuProcess = nil
                        self.stopHostAdbBridge()
                        self.session?.stopAll()
                        self.session = nil
                        self.audioSink.stop()
                        self.isRunning = false
                        self.isScreenOff = false
                        self.statusText = code == 0 ? "Stopped" : "QEMU exited (\(code))"
                    }
                }
            }

            try proc.run()
            self.qemuProcess = proc
            self.isRunning = true
            statusText = "Booting \(spec.osName)..."
            sess.connectVnc()
            startHostAdbBridge()
            objectWillChange.send()
            EmulatorRegistry.shared.objectWillChange.send()
        } catch {
            statusText = "Launch failed: \(error.localizedDescription)"
            stop()
        }
    }

    func stop() {
        stopLogcat()
        stopHostAdbBridge()
        session?.stopAll()
        session = nil
        listenerAdapter = nil
        audioSink.stop()

        if let proc = qemuProcess {
            qemuProcess = nil
            if proc.isRunning {
                proc.terminate()
            }
        }
        isRunning = false
        isScreenOff = false
        statusText = "Stopped"
        EmulatorRegistry.shared.objectWillChange.send()
    }

    func restart() {
        stop()
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { [weak self] in
            self?.start()
        }
    }

    // MARK: - Host ADB Server Auto-Connect (Android Studio)

    var adbConnectCommand: String {
        "adb connect 127.0.0.1:\(spec.adbPort)"
    }

    func setAdbAutoConnectEnabled(_ enabled: Bool) {
        adbAutoConnectEnabled = enabled
        UserDefaults.standard.set(enabled, forKey: Self.adbAutoConnectDefaultsKey)
        if !enabled {
            stopHostAdbBridge()
        } else if isRunning {
            startHostAdbBridge()
        }
    }

    func reconnectHostAdbBridge() {
        guard isRunning, adbAutoConnectEnabled else { return }
        if hostAdbBridge == nil {
            startHostAdbBridge()
        } else {
            hostAdbBridge?.reconnectNow()
        }
    }

    func copyAdbConnectCommand() {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(adbConnectCommand, forType: .string)
        showToast("Copied: \(adbConnectCommand)")
    }

    private func startHostAdbBridge() {
        guard adbAutoConnectEnabled else {
            hostAdbStatus = .off
            return
        }
        if hostAdbBridge != nil {
            return
        }
        let bridge = HostAdbBridge(devicePort: Int(spec.adbPort))
        bridge.onStatus = { [weak self] status in
            DispatchQueue.main.async {
                self?.hostAdbStatus = status
            }
        }
        hostAdbBridge = bridge
        hostAdbStatus = .waitingForAdbServer
        bridge.start()
    }

    private func stopHostAdbBridge() {
        hostAdbBridge?.stop()
        hostAdbBridge = nil
        hostAdbStatus = .off
    }

    // MARK: - Input Forwarding

    func sendPointer(x: Int32, y: Int32, pressed: Bool) {
        session?.sendPointer(x: x, y: y, pressed: pressed)
    }

    func sendKey(keysym: Int32, down: Bool) {
        session?.sendKey(keysym: keysym, down: down)
    }

    func tapKey(_ keysym: Int32) {
        session?.tapKey(keysym: keysym)
    }

    func holdKey(_ keysym: Int32, holdMs: Int64) {
        session?.holdKey(keysym: keysym, holdMs: holdMs)
    }

    func tapHome() { tapKey(GuestKeyMap.shared.KEYSYM_HOME) }
    func holdHome() { holdKey(GuestKeyMap.shared.KEYSYM_HOME, holdMs: 750) }
    func tapBack() { tapKey(GuestKeyMap.shared.KEYSYM_BACK) }
    func tapMenu() { tapKey(GuestKeyMap.shared.KEYSYM_MENU) }
    func tapLockPower() { session?.tapLockPower() }
    func holdLockPower() { session?.holdLockPower() }

    // MARK: - Developer Tools (APK Install, Screenshot, Logcat)

    func installApk(at fileURL: URL) {
        guard let sess = session, isRunning else {
            showToast("Start \(spec.title) before installing APKs")
            return
        }
        showToast("Installing \(fileURL.lastPathComponent)...")
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let output: String
            do {
                let data = try Data(contentsOf: fileURL)
                output = sess.installApkData(apkData: data, fileName: fileURL.lastPathComponent)
            } catch {
                output = "Error reading APK: \(error.localizedDescription)"
            }
            DispatchQueue.main.async {
                let clean = output.trimmingCharacters(in: .whitespacesAndNewlines)
                self?.showToast(clean.isEmpty ? "Install complete" : clean)
            }
        }
    }

    func saveScreenshot() {
        guard let image = currentFrame else {
            showToast("No frame available yet")
            return
        }
        let pictures = FileManager.default.urls(for: .picturesDirectory, in: .userDomainMask).first
            ?? URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("Pictures")
        let dir = pictures.appendingPathComponent("MiniDroid", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)

        let fmt = DateFormatter()
        fmt.dateFormat = "yyyyMMdd_HHmmss"
        let outURL = dir.appendingPathComponent("MiniDroid_\(spec.id)_\(fmt.string(from: Date())).png")

        let rep = NSBitmapImageRep(cgImage: image)
        if let png = rep.representation(using: .png, properties: [:]) {
            do {
                try png.write(to: outURL)
                showToast("Saved screenshot: \(outURL.lastPathComponent)")
            } catch {
                showToast("Screenshot failed: \(error.localizedDescription)")
            }
        }
    }

    func toggleLogcat() {
        showLogcat.toggle()
        if showLogcat {
            startLogcat()
        } else {
            stopLogcat()
        }
    }

    func startLogcat() {
        guard let sess = session, isRunning else { return }
        logcatLines.removeAll()
        let adapter = LogcatAdapter(controller: self)
        self.logcatAdapter = adapter
        sess.startLogcat(logcatListener: adapter)
    }

    func stopLogcat() {
        session?.stopLogcat()
        logcatAdapter = nil
    }

    func showToast(_ msg: String) {
        toastMessage = msg
        DispatchQueue.main.asyncAfter(deadline: .now() + 3.5) { [weak self] in
            if self?.toastMessage == msg {
                self?.toastMessage = nil
            }
        }
    }

    // MARK: - Binary / Resource Resolution

    private func resolveQemuBinaryPath() -> String? {
        let fm = FileManager.default
        if let bundled = Bundle.main.executableURL?
            .deletingLastPathComponent()
            .appendingPathComponent("qemu-system-arm").path,
           fm.isExecutableFile(atPath: bundled) {
            return bundled
        }
        // Fallback for local `swift run` development inside repo checkout
        let devPaths = [
            "build-macos/out/arm64/MacOS/qemu-system-arm",
            "../build-macos/out/arm64/MacOS/qemu-system-arm",
            "/opt/homebrew/bin/qemu-system-arm"
        ]
        for rel in devPaths {
            if fm.isExecutableFile(atPath: rel) {
                return URL(fileURLWithPath: rel).path
            }
        }
        return nil
    }

    private func resolveKeymapsDirPath() -> String? {
        let fm = FileManager.default
        if let res = Bundle.main.resourceURL?.appendingPathComponent("keymaps"),
           fm.fileExists(atPath: res.path) {
            return res.deletingLastPathComponent().path
        }
        return nil
    }

    // MARK: - KMP Listener Adapters

    private final class ListenerAdapter: NSObject, MacosEmulatorListener {
        weak var controller: EmulatorController?
        let audioSink: MacAudioSink

        init(controller: EmulatorController, audioSink: MacAudioSink) {
            self.controller = controller
            self.audioSink = audioSink
        }

        func onVncConnected(width: Int32, height: Int32) {
            let ctrl = self.controller
            DispatchQueue.main.async { [weak ctrl] in
                guard let c = ctrl else { return }
                c.frameSize = CGSize(width: Int(width), height: Int(height))
                c.statusText = "\(c.spec.osName) (\(width)\u{00D7}\(height))"
            }
        }

        func onVncFrame(rgbaData: Data, width: Int32, height: Int32) {
            let w = Int(width)
            let h = Int(height)
            guard w > 0, h > 0, rgbaData.count >= w * h * 4 else { return }
            guard let provider = CGDataProvider(data: rgbaData as CFData) else { return }
            let colorSpace = CGColorSpaceCreateDeviceRGB()
            let bitmapInfo = CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipLast.rawValue)
            guard let cgImage = CGImage(
                width: w,
                height: h,
                bitsPerComponent: 8,
                bitsPerPixel: 32,
                bytesPerRow: w * 4,
                space: colorSpace,
                bitmapInfo: bitmapInfo,
                provider: provider,
                decode: nil,
                shouldInterpolate: true,
                intent: .defaultIntent
            ) else { return }

            let ctrl = self.controller
            DispatchQueue.main.async { [weak ctrl] in
                ctrl?.currentFrame = cgImage
            }
        }

        func onVncDisconnected(reason: String) {
            let ctrl = self.controller
            DispatchQueue.main.async { [weak ctrl] in
                guard let c = ctrl, c.isRunning else { return }
                c.statusText = "Connecting (\(reason))..."
            }
        }

        func onScreenStateChanged(screenOn: Bool) {
            let ctrl = self.controller
            DispatchQueue.main.async { [weak ctrl] in
                ctrl?.isScreenOff = !screenOn
            }
        }

        func onAudioPcm(pcmData: Data) {
            audioSink.writePcm16Stereo(pcmData)
        }

        func onAudioIdle() {
            audioSink.pauseAndFlush()
        }
    }

    private final class LogcatAdapter: NSObject, MacosLogcatListener {
        weak var controller: EmulatorController?

        init(controller: EmulatorController) {
            self.controller = controller
        }

        func onLogLine(line: String) {
            let ctrl = self.controller
            DispatchQueue.main.async { [weak ctrl] in
                guard let c = ctrl else { return }
                c.logcatLines.append(line)
                if c.logcatLines.count > 1500 {
                    c.logcatLines.removeFirst(c.logcatLines.count - 1500)
                }
            }
        }

        func onLogEnded(error: String?) {
            if let error {
                let ctrl = self.controller
                DispatchQueue.main.async { [weak ctrl] in
                    ctrl?.logcatLines.append("[logcat] \(error)")
                }
            }
        }
    }
}
