# MiniDroid Architecture

MiniDroid runs classic 32-bit ARM Android OS images inside a modern **QEMU 11.1.3** (`arm-softmmu` + `aarch64` TCG JIT) binary cross-compiled for Android `arm64-v8a` and controlled by a pure-Kotlin Android host app.

## 1. Goldfish Virtual Board (`goldfish/hw/arm/goldfish/`)

Clean QEMU 11 port of the classic Android Goldfish ARM926EJ-S platform (`-M goldfish`, `board_id=1441`, up to `512 MiB` RAM):

- **`goldfish_android.c`** — Machine definition, ARM926EJ-S CPU, RAM layout (up to 512 MiB), kernel/initrd loading, and device instantiation.
- **`goldfish_bus.c`** — `goldfish_pic` (32-IRQ controller), `goldfish_pdev_bus` (platform device discovery bus), and `goldfish_memlog`.
- **`goldfish_timer.c`** — Programmable system timer and real-time clock (`goldfish_rtc`).
- **`goldfish_tty.c`** — Serial consoles (`ttyS0` kernel console, `ttyS1` QEMUD multiplexer).
- **`goldfish_nand.c`** — MTD flash controller supporting both YAFFS2 (2048 B page + 64 B OOB) and auto-detected ext4 partitions (512 B sectors, 0 OOB, read-only direct mount for `/system`):
  - `system`: 256 MiB+ (YAFFS2 temp copy-on-write, or direct read-only ext4)
  - `userdata`: 512 MiB (persistent `/data`)
  - `cache`: 64 MiB
- **`goldfish_fb.c`** — Dynamic-resolution RGB565 framebuffer (`320×480` phone, `480×800` ICS, `1024×600` Honeycomb tablet, `320×320` round MiniWear) → QEMU `DisplaySurface`/VNC with non-stalling 16 ms frame completion.
- **`goldfish_audio.c`** — `/dev/eac` double-buffered 44.1 kHz 16-bit stereo PCM streamed over local `audio0` TCP chardev.
- **`goldfish_events.c`** — `qwerty` keypad, `KEY_CAMERA` shutter, and 1:1 absolute touchscreen reporting exact bounds via `PAGE_ABSDATA` (compatible with Android 1.6 through 4.4W `InputReader`).
- **`goldfish_mmc.c`** — SD/MMC block controller mounting sparse FAT32 `sdcard.img` (256 MB – 2 GB) at `/sdcard`.
- **`goldfish_battery.c`** — Virtual battery/AC power status.
- **Networking (`smc91c111` + patched `libslirp`)** — Guest `eth0` at `10.0.2.15`, host gateway `10.0.2.2`, DNS `10.0.2.3`, and stock root `adbd` forwarded to loopback.

## 2. Android Host Native Engine (`libqemu.so`)

Cross-compiled against Android NDK 27 (`aarch64-linux-android28`) into a single self-contained ~12 MB PIE executable (`libqemu.so`) linking only Android system libraries (`libc`, `libm`, `libdl`, `libz`):

- Statically linked dependencies: `glib2`, `pixman`, `libslirp` (with `goldfish/libslirp-4.9.0-android-dns.patch` for `SLIRP_RESOLV_CONF` + `8.8.8.8`/`1.1.1.1` fallback), `libfdt`, `pcre2`, `libffi`, a minimal `libintl` stub, and Termux's `setjmp-aarch64` shim.
- Packaged with `useLegacyPackaging = true` so Android 10+ extracts `libqemu.so` into the executable `nativeLibraryDir` (W^X compliant).

## 3. Kotlin Host App & Host ↔ Guest Bridges (`android-app/`)

- **`EmulatorService.kt`** — Foreground service managing `libqemu.so`, live host Wi-Fi/Mobile Data DNS synchronization (`ConnectivityManager.NetworkCallback` → `<filesDir>/resolv.conf`), and per-flavor loopback ports.
- **`VncClient.kt` + `EmulatorView.kt`** — Pure-Kotlin RFB 3.8 client with off-UI-thread pointer/key writer (`MiniDroidVncWriter`), aspect-ratio-preserving rendering (plus circular watch clip & bezel for MiniWear), soft keyboard IME bridge, and instant PNG framebuffer capture.
- **`QemudServer.kt` + `VirtualModemServer.kt`** — Multiplexes Android's `qemud` (`/dev/ttyS1`, `android.qemud=ttyS1`) for:
  - `gsm`: Virtual 3G AT modem (`AT+CGACT`, `AT+CGDCONT`, `%CTZV` NITZ clock sync)
  - `sensors`: Live host Accelerometer, Magnetic Field, and Orientation via `SensorManager` (with persistent orientation lock)
  - `boot-properties` (`qemu.sf.lcd_density`, `dalvik.vm.heapsize`, `ro.emulator.circular`) & `hw-control`
- **`AudioPlaybackServer.kt`** — Streams raw 44.1 kHz stereo PCM from `goldfish_audio` directly into Android's `AudioTrack`.
- **`AdbClient.kt` + `SharedStorageActivity.kt` + `SharedHttpServer.kt`** — Pure-Kotlin ADB smart-socket & `SYNC` client for two-way `/sdcard/Shared` file transfer, staged APK installation (`/data/local/tmp/` + `chmod 644` + `pm install -r`), in-app Logcat, and local HTTP file browser (`http://10.0.2.2:<port>/`).
- **`ImageInstaller.kt` + `Fat32Formatter.kt`** — Versioned ROM extraction (`GUEST_ROM_VERSION`) and pure-Kotlin sparse FAT32 formatter (256 MB – 2 GB in milliseconds).

## 4. Per-Flavor Port Allocation (`GuestProfile.kt`)

Each Gradle product flavor defines a unique `GUEST_PORT_OFFSET` so multiple flavors can be installed and even run side-by-side without localhost port collisions:

| Flavor | Package ID | CPU | Offset | VNC | ADB | QEMUD | Audio | HTTP |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `sooner` (M3-rc37) | `id.neotica.minidroid.sooner` | `arm926` | `90` | `5991` (`:91`) | `15645` | `15646` | `15648` | `18170` |
| `base` (1.0) | `id.neotica.minidroid.base` | `arm926` | `100` | `6001` (`:101`) | `15655` | `15656` | `15658` | `18180` |
| `cupcake` (1.5) | `id.neotica.minidroid.cupcake` | `arm926` | `50` | `5951` (`:51`) | `15605` | `15606` | `15608` | `18130` |
| `donut` (1.6) | `id.neotica.minidroid.donut` | `arm926` | `0` | `5901` (`:1`) | `15555` | `15556` | `15558` | `18080` |
| `eclair` (2.1) | `id.neotica.minidroid.eclair` | `arm926` | `60` | `5961` (`:61`) | `15615` | `15616` | `15618` | `18140` |
| `froyo` (2.2) | `id.neotica.minidroid.froyo` | `arm926` | `10` | `5911` (`:11`) | `15565` | `15566` | `15568` | `18090` |
| `gingerbread` (2.3) | `id.neotica.minidroid.gingerbread` | `arm926` | `30` | `5931` (`:31`) | `15585` | `15586` | `15588` | `18110` |
| `honeycomb` (3.2) | `id.neotica.minidroid.honeycomb` | `arm926` | `20` | `5921` (`:21`) | `15575` | `15576` | `15578` | `18100` |
| `ics` (4.0) | `id.neotica.minidroid.ics` | `cortex-a8` | `40` | `5941` (`:41`) | `15595` | `15596` | `15598` | `18120` |
| `wear` (MiniWear 4.4W) | `id.neotica.minidroid.wear` | `cortex-a8` | `70` | `5971` (`:71`) | `15625` | `15626` | `15628` | `18150` |
| `wear71` (MiniWear 7.1) | `id.neotica.minidroid.wear71` | `cortex-a8` | `80` | `5981` (`:81`) | `15635` | `15636` | `15638` | `18160` |
| `neoticaDonut` (NeoticaOS 1.6) | `id.neotica.minidroid.neotica.donut` | `arm926` | `110` | `6011` (`:111`) | `15665` | `15666` | `15668` | `18190` |
| `neoticaFroyo` (NeoticaOS 2.2) | `id.neotica.minidroid.neotica.froyo` | `arm926` | `120` | `6021` (`:121`) | `15675` | `15676` | `15678` | `18200` |

## 5. macOS Host ADB Auto-Connect (`macos-app/Sources/MiniDroidMac/HostAdbBridge.swift`)

Each running flavor's QEMU user-networking forwards `127.0.0.1:<adbPort>` to guest `adbd` on port 5555. On the macOS desktop app, `HostAdbBridge` registers that endpoint with the **host ADB server** (the same server Android Studio and `adb` use on `127.0.0.1:5037`, or `ANDROID_ADB_SERVER_ADDRESS`/`ANDROID_ADB_SERVER_PORT` if set):

- Uses the host ADB server smart-socket protocol directly (`host:connect:127.0.0.1:<adbPort>` / `host:disconnect:...`) — no dependency on locating the `adb` binary.
- Default **ON** (`adbAutoConnectEnabled` UserDefaults key); the emulator toolbar **ADB** menu shows live status, toggles auto-connect, offers **Reconnect ADB Now**, and copies `adb connect 127.0.0.1:<adbPort>`.
- Retries every 2 s while the VM runs (waiting for ADB server / guest adbd), then heartbeats every 8 s so a restarted ADB server re-registers automatically. Stop / window close / app quit disconnects the endpoint.
- Android Studio sees the guest as a **network ADB device** (`127.0.0.1:<adbPort>`) — install/debug/logcat work; emulator-console features (cold boot, snapshots, AVD controls) do not apply.

## 6. ROM Customization (`scripts/inject-system-apk.py`)

Directly modifies stock YAFFS2 `system.img` (2048 + 64 B OOB, 64-page erase-block aligned) without unpacking/repacking the entire filesystem:
1. Appends `HoloMarket.apk` into `/system/app/HoloMarket.apk` (`0644 root:root`).
2. Patches `/system/build.prop` to default `ro.product.locale.language=en` and `ro.product.locale.region=US`.
3. Appends a one-time first-boot hook to `/system/etc/init.goldfish.sh` that initializes English locale (`persist.sys.language=en`, `persist.sys.country=US`) and pins HoloMarket next to Browser in `launcher.db`.
