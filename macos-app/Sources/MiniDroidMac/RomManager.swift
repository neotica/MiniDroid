import CryptoKit
import Foundation
import MiniDroidCore

/// Paths for an installed ROM and its mutable per-instance disk images.
struct InstalledRomPaths {
    let kernel: URL
    let ramdisk: URL
    let system: URL
    let userdataBase: URL
    let fingerprint: String
}

struct InstanceDiskPaths {
    let instanceDir: URL
    let userdata: URL
    let cache: URL
    let sdcard: URL
    let bootLog: URL
}

/// Manages ROM downloads, SHA-256 verification, local NeoticaOS tarball imports, and VM disk storage
/// under ~/Library/Application Support/MiniDroid/.
@MainActor
final class RomManager: ObservableObject {
    static let shared = RomManager()

    @Published var installedFingerprints: [String: String] = [:]
    @Published var availableNeoticaUpdates: [String: String] = [:]
    @Published var isCheckingUpdates: Bool = false
    @Published var busyFlavors: [String: String] = [:]
    @Published var lastError: String? = nil

    let baseDir: URL
    let romsDir: URL
    let instancesDir: URL
    let sharedFolderDir: URL

    private let fm = FileManager.default

    private init() {
        let appSupport = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("Library/Application Support")
        self.baseDir = appSupport.appendingPathComponent("MiniDroid", isDirectory: true)
        self.romsDir = baseDir.appendingPathComponent("roms", isDirectory: true)
        self.instancesDir = baseDir.appendingPathComponent("instances", isDirectory: true)
        self.sharedFolderDir = baseDir.appendingPathComponent("shared", isDirectory: true)

        try? fm.createDirectory(at: romsDir, withIntermediateDirectories: true)
        try? fm.createDirectory(at: instancesDir, withIntermediateDirectories: true)
        try? fm.createDirectory(at: sharedFolderDir, withIntermediateDirectories: true)

        refreshInstalledStatus()
    }

    func romDirectory(for flavorId: String) -> URL {
        romsDir.appendingPathComponent(flavorId, isDirectory: true)
    }

    func instanceDirectory(for flavorId: String) -> URL {
        instancesDir.appendingPathComponent(flavorId, isDirectory: true)
    }

    func installedRom(for flavorId: String) -> InstalledRomPaths? {
        let dir = romDirectory(for: flavorId)
        let kernel = dir.appendingPathComponent("kernel-qemu")
        let ramdisk = dir.appendingPathComponent("ramdisk.img")
        let system = dir.appendingPathComponent("system.img")
        let userdata = dir.appendingPathComponent("userdata-base.img")
        let fpFile = dir.appendingPathComponent("rom.fingerprint")

        guard fm.fileExists(atPath: kernel.path),
              fm.fileExists(atPath: ramdisk.path),
              fm.fileExists(atPath: system.path),
              fm.fileExists(atPath: userdata.path) else {
            return nil
        }
        let fp = (try? String(contentsOf: fpFile, encoding: .utf8))?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? "installed"
        return InstalledRomPaths(
            kernel: kernel,
            ramdisk: ramdisk,
            system: system,
            userdataBase: userdata,
            fingerprint: fp
        )
    }

    func refreshInstalledStatus() {
        var map: [String: String] = [:]
        for spec in FlavorCatalog.shared.all {
            if let installed = installedRom(for: spec.id) {
                map[spec.id] = installed.fingerprint
            }
        }
        installedFingerprints = map
    }

    /// Queries GitHub Releases once per NeoticaOS repository to discover newer firmware
    /// for any installed NeoticaOS flavor without requiring a MiniDroid Desktop app update.
    func checkNeoticaUpdates() async {
        guard !isCheckingUpdates else { return }
        isCheckingUpdates = true
        defer { isCheckingUpdates = false }

        let neoticaSpecs = FlavorCatalog.shared.all.filter {
            MacosRomMetadata.shared.isNeoticaRelease(spec: $0)
        }
        let grouped = Dictionary(grouping: neoticaSpecs) {
            MacosRomMetadata.shared.neoticaRepo(spec: $0) ?? "neotica-systems/NeoticaOS"
        }

        var foundUpdates = availableNeoticaUpdates
        for (repo, specs) in grouped {
            guard let apiURL = URL(string: "https://api.github.com/repos/\(repo)/releases?per_page=30") else {
                continue
            }
            var req = URLRequest(url: apiURL)
            req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
            req.setValue("MiniDroid-macOS", forHTTPHeaderField: "User-Agent")

            do {
                let (data, response) = try await URLSession.shared.data(for: req)
                guard let http = response as? HTTPURLResponse, http.statusCode == 200 else { continue }
                let releases = try JSONDecoder().decode([GitHubRelease].self, from: data)
                for spec in specs {
                    guard let installedFp = installedFingerprints[spec.id] else {
                        foundUpdates.removeValue(forKey: spec.id)
                        continue
                    }
                    let filter = MacosRomMetadata.shared.neoticaAssetFilter(spec: spec) ?? "firmware"
                    if let (latest, _) = findLatestNeoticaRelease(in: releases, filter: filter),
                       MacosRomMetadata.shared.isNewerNeoticaTag(candidateTag: latest.tag_name, currentFingerprint: installedFp) {
                        foundUpdates[spec.id] = latest.tag_name
                    } else {
                        foundUpdates.removeValue(forKey: spec.id)
                    }
                }
            } catch {
                // Offline or rate-limited; leave existing state untouched
            }
        }
        availableNeoticaUpdates = foundUpdates
    }

    func ensureInstanceDisks(for flavorId: String, rom: InstalledRomPaths, sdCardSizeMb: Int32 = 512) throws -> InstanceDiskPaths {
        let dir = instanceDirectory(for: flavorId)
        try fm.createDirectory(at: dir, withIntermediateDirectories: true)

        let userdata = dir.appendingPathComponent("userdata.img")
        let cache = dir.appendingPathComponent("cache.img")
        let sdcard = dir.appendingPathComponent("sdcard.img")
        let bootLog = dir.appendingPathComponent("boot.log")

        if !fm.fileExists(atPath: userdata.path) {
            try fm.copyItem(at: rom.userdataBase, to: userdata)
        }
        let needsExt4Cache = isExt4Image(rom.system) || isExt4Image(rom.userdataBase)
        let cacheSize = (try? fm.attributesOfItem(atPath: cache.path)[.size] as? NSNumber)?.int64Value ?? -1
        if !fm.fileExists(atPath: cache.path) || (needsExt4Cache && cacheSize < 4096) {
            if needsExt4Cache {
                try createExt4CacheImage(at: cache, fallbackUserdata: rom.userdataBase)
            } else {
                fm.createFile(atPath: cache.path, contents: Data())
            }
        }
        if !fm.fileExists(atPath: sdcard.path) {
            MacosRomMetadata.shared.ensureSdCardImage(path: sdcard.path, sizeMb: sdCardSizeMb)
        }

        return InstanceDiskPaths(
            instanceDir: dir,
            userdata: userdata,
            cache: cache,
            sdcard: sdcard,
            bootLog: bootLog
        )
    }

    private func isExt4Image(_ url: URL) -> Bool {
        guard let fh = try? FileHandle(forReadingFrom: url) else { return false }
        defer { try? fh.close() }
        do {
            try fh.seek(toOffset: 1024 + 56)
            if let magic = try fh.read(upToCount: 2), magic.count == 2 {
                return magic[0] == 0x53 && magic[1] == 0xEF
            }
        } catch {
            return false
        }
        return false
    }

    private func resolveExt4CacheTemplate() -> URL? {
        var candidates: [URL] = []
        if let resURL = Bundle.main.resourceURL {
            candidates.append(resURL.appendingPathComponent("ext4-cache-64m.img.gz"))
        }
        // Local repo checkout fallback during `swift run`
        candidates.append(URL(fileURLWithPath: "macos-app/Resources/ext4-cache-64m.img.gz"))
        candidates.append(URL(fileURLWithPath: "../macos-app/Resources/ext4-cache-64m.img.gz"))
        return candidates.first { fm.fileExists(atPath: $0.path) }
    }

    private func createExt4CacheImage(at destination: URL, fallbackUserdata: URL) throws {
        if fm.fileExists(atPath: destination.path) {
            try fm.removeItem(at: destination)
        }
        if let template = resolveExt4CacheTemplate() {
            let tmpOut = destination.appendingPathExtension("tmp")
            if fm.fileExists(atPath: tmpOut.path) {
                try? fm.removeItem(at: tmpOut)
            }
            fm.createFile(atPath: tmpOut.path, contents: nil)
            let outHandle = try FileHandle(forWritingTo: tmpOut)
            let proc = Process()
            proc.executableURL = URL(fileURLWithPath: "/usr/bin/gzip")
            proc.arguments = ["-dc", template.path]
            proc.standardOutput = outHandle
            proc.standardError = FileHandle.nullDevice
            try proc.run()
            proc.waitUntilExit()
            try? outHandle.close()
            if proc.terminationStatus == 0 {
                try fm.moveItem(at: tmpOut, to: destination)
                return
            }
            try? fm.removeItem(at: tmpOut)
        }
        // Fallback: clone stock empty ext4 userdata image
        try fm.copyItem(at: fallbackUserdata, to: destination)
    }

    func wipeInstanceData(for flavorId: String) throws {
        let dir = instanceDirectory(for: flavorId)
        for name in ["userdata.img", "cache.img", "boot.log"] {
            let file = dir.appendingPathComponent(name)
            if fm.fileExists(atPath: file.path) {
                try fm.removeItem(at: file)
            }
        }
    }

    func deleteInstalledRom(for flavorId: String) throws {
        let dir = romDirectory(for: flavorId)
        if fm.fileExists(atPath: dir.path) {
            try fm.removeItem(at: dir)
        }
        availableNeoticaUpdates.removeValue(forKey: flavorId)
        refreshInstalledStatus()
    }

    func downloadRom(for spec: GuestFlavorSpec) async {
        guard busyFlavors[spec.id] == nil else { return }
        lastError = nil
        busyFlavors[spec.id] = "Resolving release..."

        do {
            if MacosRomMetadata.shared.isNeoticaRelease(spec: spec) {
                try await downloadNeoticaRelease(spec: spec)
                // Clear cache.img so Dalvik/cache rebuilds cleanly against updated system.img
                let cacheFile = instanceDirectory(for: spec.id).appendingPathComponent("cache.img")
                if fm.fileExists(atPath: cacheFile.path) {
                    try? fm.removeItem(at: cacheFile)
                }
            } else {
                try await downloadAndroidSdkRom(spec: spec)
            }
            availableNeoticaUpdates.removeValue(forKey: spec.id)
            refreshInstalledStatus()
        } catch {
            lastError = "Failed to download \(spec.title): \(error.localizedDescription)"
        }

        busyFlavors.removeValue(forKey: spec.id)
    }

    /// Imports a local firmware archive (.tar.gz / .tgz / .zip) or extracted folder containing
    /// kernel-qemu, ramdisk.img, system.img, and userdata.img into a flavor slot.
    func importLocalFirmware(from sourceURL: URL, for spec: GuestFlavorSpec) async {
        guard busyFlavors[spec.id] == nil else { return }
        lastError = nil
        busyFlavors[spec.id] = "Importing \(sourceURL.lastPathComponent)..."

        do {
            let tag = "local:\(sourceURL.lastPathComponent)"
            let workDir = fm.temporaryDirectory.appendingPathComponent("minidroid-import-\(UUID().uuidString)", isDirectory: true)
            try fm.createDirectory(at: workDir, withIntermediateDirectories: true)
            defer { try? fm.removeItem(at: workDir) }

            var isDir: ObjCBool = false
            fm.fileExists(atPath: sourceURL.path, isDirectory: &isDir)

            let searchRoot: URL
            if isDir.boolValue {
                searchRoot = sourceURL
            } else if sourceURL.path.hasSuffix(".tar.gz") || sourceURL.path.hasSuffix(".tgz") {
                try await runProcess("/usr/bin/tar", args: ["-xzf", sourceURL.path, "-C", workDir.path])
                searchRoot = workDir
            } else if sourceURL.path.hasSuffix(".zip") {
                try await runProcess("/usr/bin/unzip", args: ["-oq", sourceURL.path, "-d", workDir.path])
                searchRoot = workDir
            } else {
                throw RomError.unsupportedArchive("Select a .tar.gz firmware bundle, .zip SDK image, or extracted ROM folder.")
            }

            try stageExtractedImages(from: searchRoot, flavorId: spec.id, tag: tag)
            availableNeoticaUpdates.removeValue(forKey: spec.id)
            refreshInstalledStatus()
        } catch {
            lastError = "Import failed: \(error.localizedDescription)"
        }

        busyFlavors.removeValue(forKey: spec.id)
    }

    // MARK: - Private Downloaders

    private struct GitHubRelease: Decodable {
        let tag_name: String
        let draft: Bool?
        let prerelease: Bool?
        let assets: [GitHubAsset]
    }

    private struct GitHubAsset: Decodable {
        let name: String
        let browser_download_url: String
    }

    private func findLatestNeoticaRelease(
        in releases: [GitHubRelease],
        filter: String
    ) -> (GitHubRelease, GitHubAsset)? {
        func findMatch(in list: [GitHubRelease]) -> (GitHubRelease, GitHubAsset)? {
            for rel in list where rel.draft != true {
                if let tar = rel.assets.first(where: { $0.name.contains(filter) && $0.name.hasSuffix(".tar.gz") }) {
                    return (rel, tar)
                }
            }
            return nil
        }
        return findMatch(in: releases.filter { $0.prerelease != true }) ?? findMatch(in: releases)
    }

    private func downloadNeoticaRelease(spec: GuestFlavorSpec) async throws {
        let repo = MacosRomMetadata.shared.neoticaRepo(spec: spec) ?? "neotica-systems/NeoticaOS"
        let filter = MacosRomMetadata.shared.neoticaAssetFilter(spec: spec) ?? "firmware"

        let apiURL = URL(string: "https://api.github.com/repos/\(repo)/releases?per_page=30")!
        var req = URLRequest(url: apiURL)
        req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        req.setValue("MiniDroid-macOS", forHTTPHeaderField: "User-Agent")

        let (data, response) = try await URLSession.shared.data(for: req)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
            throw RomError.network("GitHub API returned status \((response as? HTTPURLResponse)?.statusCode ?? -1)")
        }

        let releases = try JSONDecoder().decode([GitHubRelease].self, from: data)
        guard let (release, tarAsset) = findLatestNeoticaRelease(in: releases, filter: filter) else {
            throw RomError.missingAsset("No NeoticaOS release matching '\(filter)' found in \(repo).")
        }

        busyFlavors[spec.id] = "Downloading \(tarAsset.name)..."
        let workDir = fm.temporaryDirectory.appendingPathComponent("minidroid-dl-\(UUID().uuidString)", isDirectory: true)
        try fm.createDirectory(at: workDir, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: workDir) }

        let tarPath = workDir.appendingPathComponent(tarAsset.name)
        let (tmpTar, _) = try await URLSession.shared.download(from: URL(string: tarAsset.browser_download_url)!)
        try fm.moveItem(at: tmpTar, to: tarPath)

        // Verify SHA-256 against SHA256SUMS.txt if present
        if let sumAsset = release.assets.first(where: { $0.name == "SHA256SUMS.txt" }),
           let sumURL = URL(string: sumAsset.browser_download_url) {
            busyFlavors[spec.id] = "Verifying SHA-256..."
            let (sumData, _) = try await URLSession.shared.data(from: sumURL)
            if let sumText = String(data: sumData, encoding: .utf8) {
                for line in sumText.split(separator: "\n") {
                    if line.contains(tarAsset.name) {
                        let expected = String(line.split(whereSeparator: { $0.isWhitespace }).first ?? "").lowercased()
                        let actual = try sha256Hex(of: tarPath)
                        if !expected.isEmpty && expected != actual {
                            throw RomError.checksumMismatch("Expected \(expected), got \(actual)")
                        }
                    }
                }
            }
        }

        busyFlavors[spec.id] = "Extracting firmware..."
        let extractDir = workDir.appendingPathComponent("extracted", isDirectory: true)
        try fm.createDirectory(at: extractDir, withIntermediateDirectories: true)
        try await runProcess("/usr/bin/tar", args: ["-xzf", tarPath.path, "-C", extractDir.path])

        try stageExtractedImages(from: extractDir, flavorId: spec.id, tag: release.tag_name)
    }

    private func downloadAndroidSdkRom(spec: GuestFlavorSpec) async throws {
        let urls = MacosRomMetadata.shared.sdkZipUrls(spec: spec)
        guard !urls.isEmpty else {
            throw RomError.missingAsset("No download URLs configured for \(spec.title).")
        }

        let workDir = fm.temporaryDirectory.appendingPathComponent("minidroid-sdk-\(UUID().uuidString)", isDirectory: true)
        try fm.createDirectory(at: workDir, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: workDir) }

        var downloadedZip: URL? = nil
        var lastNetError: Error? = nil
        for rawUrl in urls {
            guard let url = URL(string: rawUrl) else { continue }
            busyFlavors[spec.id] = "Downloading \(url.lastPathComponent)..."
            do {
                let (tmpZip, resp) = try await URLSession.shared.download(from: url)
                if let http = resp as? HTTPURLResponse, http.statusCode != 200 {
                    throw RomError.network("HTTP \(http.statusCode) for \(url.lastPathComponent)")
                }
                let dst = workDir.appendingPathComponent(url.lastPathComponent)
                try fm.moveItem(at: tmpZip, to: dst)
                downloadedZip = dst
                break
            } catch {
                lastNetError = error
            }
        }

        guard let zipURL = downloadedZip else {
            throw lastNetError ?? RomError.network("All download mirrors failed.")
        }

        busyFlavors[spec.id] = "Extracting SDK image..."
        let extractDir = workDir.appendingPathComponent("extracted", isDirectory: true)
        try fm.createDirectory(at: extractDir, withIntermediateDirectories: true)
        try await runProcess("/usr/bin/unzip", args: ["-oq", zipURL.path, "-d", extractDir.path])

        try stageExtractedImages(from: extractDir, flavorId: spec.id, tag: zipURL.lastPathComponent)
    }

    private func stageExtractedImages(from searchRoot: URL, flavorId: String, tag: String) throws {
        guard let kernel = findFile(named: "kernel-qemu", under: searchRoot),
              let ramdisk = findFile(named: "ramdisk.img", under: searchRoot),
              let system = findFile(named: "system.img", under: searchRoot),
              let userdata = findFile(named: "userdata.img", under: searchRoot) else {
            throw RomError.missingAsset("Archive did not contain kernel-qemu, ramdisk.img, system.img, and userdata.img.")
        }

        let dstDir = romDirectory(for: flavorId)
        if fm.fileExists(atPath: dstDir.path) {
            try fm.removeItem(at: dstDir)
        }
        try fm.createDirectory(at: dstDir, withIntermediateDirectories: true)

        let dstRamdisk = dstDir.appendingPathComponent("ramdisk.img")
        try fm.copyItem(at: kernel, to: dstDir.appendingPathComponent("kernel-qemu"))
        try fm.copyItem(at: ramdisk, to: dstRamdisk)
        try fm.copyItem(at: system, to: dstDir.appendingPathComponent("system.img"))
        try fm.copyItem(at: userdata, to: dstDir.appendingPathComponent("userdata-base.img"))
        patchRamdiskIfNeeded(at: dstRamdisk, flavorId: flavorId)
        try "\(tag)\n".write(
            to: dstDir.appendingPathComponent("rom.fingerprint"),
            atomically: true,
            encoding: .utf8
        )
    }

    /// Applies the same ramdisk.img binary patches as scripts/prepare-rom.sh:
    /// 1) `/proc/cpu/alignment 4` -> `2` so ARMv5 unaligned loads (e.g. Android 3.2) fix up instead of SIGBUS
    /// 2) `ro.secure=1` -> `0` on Wear 7.1 so loopback ADB connects without host RSA prompts
    private func patchRamdiskIfNeeded(at ramdiskURL: URL, flavorId: String) {
        let decProc = Process()
        decProc.executableURL = URL(fileURLWithPath: "/usr/bin/gzip")
        decProc.arguments = ["-dc", ramdiskURL.path]
        let outPipe = Pipe()
        decProc.standardOutput = outPipe
        decProc.standardError = FileHandle.nullDevice
        guard (try? decProc.run()) != nil else { return }
        var raw = outPipe.fileHandleForReading.readDataToEndOfFile()
        decProc.waitUntilExit()
        guard decProc.terminationStatus == 0, !raw.isEmpty else { return }

        var changed = false
        if replaceBytes(in: &raw, target: "write /proc/cpu/alignment 4", replacement: "write /proc/cpu/alignment 2") {
            changed = true
        }
        if flavorId == "wear71" {
            if replaceBytes(in: &raw, target: "ro.secure=1", replacement: "ro.secure=0") {
                changed = true
            }
        }
        guard changed else { return }

        let tmpOut = ramdiskURL.appendingPathExtension("patched.gz")
        fm.createFile(atPath: tmpOut.path, contents: nil)
        guard let outHandle = try? FileHandle(forWritingTo: tmpOut) else { return }
        let encProc = Process()
        encProc.executableURL = URL(fileURLWithPath: "/usr/bin/gzip")
        encProc.arguments = ["-6", "-c"]
        let inPipe = Pipe()
        encProc.standardInput = inPipe
        encProc.standardOutput = outHandle
        encProc.standardError = FileHandle.nullDevice
        guard (try? encProc.run()) != nil else {
            try? outHandle.close()
            try? fm.removeItem(at: tmpOut)
            return
        }
        inPipe.fileHandleForWriting.write(raw)
        try? inPipe.fileHandleForWriting.close()
        encProc.waitUntilExit()
        try? outHandle.close()
        if encProc.terminationStatus == 0 {
            try? fm.removeItem(at: ramdiskURL)
            try? fm.moveItem(at: tmpOut, to: ramdiskURL)
        } else {
            try? fm.removeItem(at: tmpOut)
        }
    }

    private func replaceBytes(in data: inout Data, target: String, replacement: String) -> Bool {
        let needle = Data(target.utf8)
        let repl = Data(replacement.utf8)
        guard needle.count == repl.count, !needle.isEmpty else { return false }
        var changed = false
        var searchStart = data.startIndex
        while let range = data.range(of: needle, options: [], in: searchStart..<data.endIndex) {
            data.replaceSubrange(range, with: repl)
            searchStart = range.upperBound
            changed = true
        }
        return changed
    }

    private func findFile(named target: String, under root: URL) -> URL? {
        guard let enumerator = fm.enumerator(
            at: root,
            includingPropertiesForKeys: [.isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else { return nil }
        for case let fileURL as URL in enumerator {
            if fileURL.lastPathComponent == target {
                return fileURL
            }
        }
        return nil
    }

    private func sha256Hex(of fileURL: URL) throws -> String {
        let handle = try FileHandle(forReadingFrom: fileURL)
        defer { try? handle.close() }
        var hasher = SHA256()
        while true {
            let chunk = try handle.read(upToCount: 1 << 20) ?? Data()
            if chunk.isEmpty { break }
            hasher.update(data: chunk)
        }
        return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }

    private func runProcess(_ executable: String, args: [String]) async throws {
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            DispatchQueue.global(qos: .userInitiated).async {
                let proc = Process()
                proc.executableURL = URL(fileURLWithPath: executable)
                proc.arguments = args
                let pipe = Pipe()
                proc.standardError = pipe
                proc.standardOutput = FileHandle.nullDevice
                do {
                    try proc.run()
                    proc.waitUntilExit()
                    if proc.terminationStatus == 0 {
                        cont.resume()
                    } else {
                        let errData = pipe.fileHandleForReading.readDataToEndOfFile()
                        let errStr = String(data: errData, encoding: .utf8) ?? "exit \(proc.terminationStatus)"
                        cont.resume(throwing: RomError.extractionFailed(errStr))
                    }
                } catch {
                    cont.resume(throwing: error)
                }
            }
        }
    }
}

enum RomError: LocalizedError {
    case network(String)
    case missingAsset(String)
    case checksumMismatch(String)
    case unsupportedArchive(String)
    case extractionFailed(String)

    var errorDescription: String? {
        switch self {
        case .network(let m),
             .missingAsset(let m),
             .checksumMismatch(let m),
             .unsupportedArchive(let m),
             .extractionFailed(let m):
            return m
        }
    }
}
