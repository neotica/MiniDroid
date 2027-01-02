import Darwin
import Foundation

/// Status of the host ADB server auto-connect bridge for a running MiniDroid flavor.
enum HostAdbBridgeStatus: Equatable {
    case off
    case waitingForAdbServer
    case waitingForGuest
    case connected(String)

    var summary: String {
        switch self {
        case .off:
            return "ADB auto-connect is off"
        case .waitingForAdbServer:
            return "Waiting for ADB server (open Android Studio or run adb start-server)"
        case .waitingForGuest:
            return "Waiting for guest ADB..."
        case .connected(let endpoint):
            return "ADB connected: \(endpoint)"
        }
    }

    var systemImageName: String {
        switch self {
        case .off:
            return "power"
        case .waitingForAdbServer, .waitingForGuest:
            return "clock"
        case .connected:
            return "network"
        }
    }

    var isConnected: Bool {
        if case .connected = self { return true }
        return false
    }
}

/// Registers a MiniDroid flavor's loopback ADB endpoint with the host ADB server
/// (the server used by Android Studio / `adb`) using the server's smart-socket protocol.
///
/// Android Studio and `adb devices` then see the guest as a network device:
/// `127.0.0.1:<adbPort>`. No external `adb` binary is required; while the VM is running
/// the bridge retries so opening Android Studio (or restarting the ADB server) later
/// still connects automatically.
final class HostAdbBridge: @unchecked Sendable {
    typealias StatusHandler = (HostAdbBridgeStatus) -> Void

    private enum HostServiceResult {
        case serverUnavailable
        case response(ok: Bool, message: String)
    }

    /// Shared serial queue so connect/disconnect operations across multiple running flavors
    /// (and quick stop/restart cycles) stay ordered relative to each other.
    private static let sharedQueue = DispatchQueue(
        label: "id.neotica.minidroid.hostadb",
        qos: .utility
    )

    private let devicePort: Int
    private let queue = HostAdbBridge.sharedQueue
    private var running = false
    private var generation: UInt64 = 0
    private var lastPublishedStatus: HostAdbBridgeStatus = .off

    var onStatus: StatusHandler?

    init(devicePort: Int) {
        self.devicePort = devicePort
    }

    /// Starts retrying/registering with the host ADB server on a background queue.
    func start() {
        queue.async { [weak self] in
            guard let self else { return }
            self.generation &+= 1
            self.running = true
            self.publish(.waitingForAdbServer)
            self.tick(generation: self.generation)
        }
    }

    /// Stops retrying and disconnects this flavor from the host ADB server.
    func stop() {
        queue.async { [weak self] in
            guard let self else { return }
            self.running = false
            self.generation &+= 1
            _ = self.sendHostService("host:disconnect:127.0.0.1:\(self.devicePort)")
            self.publish(.off)
        }
    }

    /// Triggers an immediate retry without toggling the bridge off.
    func reconnectNow() {
        queue.async { [weak self] in
            guard let self, self.running else { return }
            self.generation &+= 1
            self.publish(.waitingForAdbServer)
            self.tick(generation: self.generation)
        }
    }

    // MARK: - Retry / heartbeat loop

    private func tick(generation: UInt64) {
        guard running, generation == self.generation else { return }
        let connectResult = sendHostService("host:connect:127.0.0.1:\(devicePort)")
        guard running, generation == self.generation else { return }

        switch connectResult {
        case .serverUnavailable:
            publish(.waitingForAdbServer)
            scheduleNext(after: 2.0)
        case .response(let ok, _):
            if ok {
                publish(.connected("127.0.0.1:\(devicePort)"))
                scheduleNext(after: 8.0)
            } else {
                publish(.waitingForGuest)
                scheduleNext(after: 2.0)
            }
        }
    }

    private func scheduleNext(after delay: TimeInterval) {
        let gen = generation
        queue.asyncAfter(deadline: .now() + delay) { [weak self] in
            guard let self, self.running, self.generation == gen else { return }
            self.tick(generation: gen)
        }
    }

    private func publish(_ status: HostAdbBridgeStatus) {
        if status == lastPublishedStatus {
            return
        }
        lastPublishedStatus = status
        let handler = onStatus
        DispatchQueue.main.async {
            handler?(status)
        }
    }

    // MARK: - Host ADB server smart-socket protocol

    private var adbServerHost: String {
        let env = ProcessInfo.processInfo.environment
        if let raw = env["ANDROID_ADB_SERVER_ADDRESS"]?.trimmingCharacters(in: .whitespacesAndNewlines),
           !raw.isEmpty {
            if raw == "localhost" {
                return "127.0.0.1"
            }
            // The socket helper currently handles IPv4 literal addresses.
            return raw
        }
        return "127.0.0.1"
    }

    private var adbServerPort: Int {
        let env = ProcessInfo.processInfo.environment
        if let raw = env["ANDROID_ADB_SERVER_PORT"]?.trimmingCharacters(in: .whitespacesAndNewlines),
           let port = Int(raw), port > 0, port <= 65535 {
            return port
        }
        return 5037
    }

    private func sendHostService(_ service: String) -> HostServiceResult {
        guard let fd = connectTcp(host: adbServerHost, port: adbServerPort, timeoutMs: 1500) else {
            return .serverUnavailable
        }
        defer { Darwin.close(fd) }

        let payload = Array(service.utf8)
        let request = String(format: "%04x", payload.count) + service
        guard sendAll(fd, Data(request.utf8)) else {
            return .serverUnavailable
        }
        guard let statusData = readExact(fd, count: 4),
              let status = String(data: statusData, encoding: .ascii) else {
            return .response(ok: false, message: "No response from ADB server")
        }
        let body = readHostResponseBody(fd)
        if status == "OKAY" {
            return .response(ok: true, message: body)
        }
        if status == "FAIL" {
            return .response(ok: false, message: body)
        }
        return .response(ok: false, message: "Unexpected ADB server response: \(status)")
    }

    private func readHostResponseBody(_ fd: Int32) -> String {
        guard let lengthData = readExact(fd, count: 4),
              let lengthText = String(data: lengthData, encoding: .ascii),
              let length = Int(lengthText, radix: 16),
              length >= 0, length <= 64 * 1024 else {
            return ""
        }
        guard length > 0, let bodyData = readExact(fd, count: length) else {
            return ""
        }
        return String(data: bodyData, encoding: .utf8) ?? ""
    }

    // MARK: - POSIX socket helpers

    private func connectTcp(host: String, port: Int, timeoutMs: Int) -> Int32? {
        let ipv4Host = host == "localhost" ? "127.0.0.1" : host
        var address = sockaddr_in()
        address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        address.sin_family = sa_family_t(AF_INET)
        address.sin_port = in_port_t(UInt16(port).bigEndian)
        let parsed = withUnsafeMutablePointer(to: &address.sin_addr) { addrPtr -> Int32 in
            addrPtr.withMemoryRebound(to: CChar.self, capacity: Int(INET_ADDRSTRLEN)) { cPtr in
                inet_pton(AF_INET, ipv4Host, cPtr)
            }
        }
        guard parsed == 1 else {
            return nil
        }

        let fd = Darwin.socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else {
            return nil
        }
        var one: Int32 = 1
        Darwin.setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))

        let originalFlags = fcntl(fd, F_GETFL, 0)
        if originalFlags >= 0 {
            _ = fcntl(fd, F_SETFL, originalFlags | O_NONBLOCK)
        }

        let connectResult = withUnsafePointer(to: &address) { addressPtr -> Int32 in
            addressPtr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sockaddrPtr in
                Darwin.connect(fd, sockaddrPtr, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        if connectResult != 0 {
            if errno != EINPROGRESS {
                Darwin.close(fd)
                return nil
            }
            var descriptor = pollfd(fd: fd, events: Int16(POLLOUT), revents: 0)
            let pollResult = poll(&descriptor, 1, Int32(timeoutMs))
            if pollResult <= 0 {
                Darwin.close(fd)
                return nil
            }
            var socketError: Int32 = 0
            var errorLength = socklen_t(MemoryLayout<Int32>.size)
            if Darwin.getsockopt(fd, SOL_SOCKET, SO_ERROR, &socketError, &errorLength) != 0
                || socketError != 0 {
                Darwin.close(fd)
                return nil
            }
        }

        if originalFlags >= 0 {
            _ = fcntl(fd, F_SETFL, originalFlags)
        }
        var timeout = timeval(
            tv_sec: timeoutMs / 1000,
            tv_usec: Int32((timeoutMs % 1000) * 1000)
        )
        Darwin.setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        Darwin.setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        return fd
    }

    private func sendAll(_ fd: Int32, _ data: Data) -> Bool {
        var offset = 0
        var success = true
        data.withUnsafeBytes { rawBuffer in
            guard let base = rawBuffer.bindMemory(to: UInt8.self).baseAddress else {
                success = false
                return
            }
            while offset < data.count {
                let sent = Darwin.send(fd, base + offset, data.count - offset, 0)
                if sent > 0 {
                    offset += sent
                } else if sent < 0 && errno == EINTR {
                    continue
                } else {
                    success = false
                    return
                }
            }
        }
        return success && offset == data.count
    }

    private func readExact(_ fd: Int32, count: Int) -> Data? {
        guard count > 0 else {
            return Data()
        }
        var data = Data(count: count)
        var offset = 0
        var success = true
        data.withUnsafeMutableBytes { rawBuffer in
            guard let base = rawBuffer.bindMemory(to: UInt8.self).baseAddress else {
                success = false
                return
            }
            while offset < count {
                let received = Darwin.recv(fd, base + offset, count - offset, 0)
                if received > 0 {
                    offset += received
                } else if received == 0 {
                    success = false
                    return
                } else if errno == EINTR {
                    continue
                } else {
                    success = false
                    return
                }
            }
        }
        return success ? data : nil
    }
}
