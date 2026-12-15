# MiniDroid

Run classic 32-bit Android (**Sooner M3**, **Android 1.0**, **Cupcake 1.5**, **Donut 1.6**, **Eclair 2.1**, **Froyo 2.2**, **Gingerbread 2.3**, **Honeycomb 3.2**, **Ice Cream Sandwich 4.0**, **Android Wear 4.4W** as **MiniWear**, and **Wear OS 7.1** as **MiniWear 7.1**) natively on modern 64-bit Android phones (`arm64-v8a`, Android 9+) — including newer 64-bit-only chips that dropped 32-bit ARM support.

Powered by a custom **QEMU 11.1.3** Goldfish ARM engine packaged as a self-contained Android app.

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/sooner.png" alt="MiniDroid Sooner (Android M3, 2007)" width="180" /><br /><sub><b>Sooner (M3, 2007)</b></sub></td>
    <td align="center"><img src="docs/screenshots/android10.png" alt="MiniDroid 1.0 (Base, 2008)" width="140" /><br /><sub><b>Android 1.0 (2008)</b></sub></td>
    <td align="center"><img src="docs/home-unlocked.png" alt="MiniDroid 1.6 running on a modern phone" width="140" /><br /><sub><b>Donut 1.6 (On Phone)</b></sub></td>
    <td align="center"><img src="docs/screenshots/wear44.png" alt="MiniWear (Android Wear 4.4W)" width="140" /><br /><sub><b>MiniWear 4.4W</b></sub></td>
    <td align="center"><img src="docs/screenshots/wear71.png" alt="MiniWear 7.1 (Wear OS 7.1)" width="140" /><br /><sub><b>MiniWear 7.1</b></sub></td>
  </tr>
</table>

## Flavors

Each Android version builds as its own standalone APK with a separate package ID and port range, so you can install and run them side-by-side:

| Flavor | Guest OS | Package ID | CPU / RAM | Display |
| --- | --- | --- | --- | --- |
| **MiniDroid Sooner** | Android M3 (`m3-rc37`, Dec 2007) | `id.neotica.minidroid.sooner` | ARMv5 / 128 MB | 320×240 (QVGA-L, D-Pad) |
| **MiniDroid 1.0** | Android 1.0 (Base, API 1) | `id.neotica.minidroid.base` | ARMv5 / 128 MB | 320×480 |
| **MiniDroid 1.5** | Android 1.5 (Cupcake, API 3) | `id.neotica.minidroid.cupcake` | ARMv5 / 128 MB | 320×480 |
| **MiniDroid 1.6** | Android 1.6 (Donut, API 4) | `id.neotica.minidroid.donut` | ARMv5 / 128 MB | 320×480 |
| **MiniDroid 2.1** | Android 2.1 (Eclair, API 7) | `id.neotica.minidroid.eclair` | ARMv5 / 256 MB | 320×480 |
| **MiniDroid 2.2** | Android 2.2 (Froyo, API 8) | `id.neotica.minidroid.froyo` | ARMv5 / 256 MB | 320×480 |
| **MiniDroid 2.3** | Android 2.3.3 (Gingerbread, API 10) | `id.neotica.minidroid.gingerbread` | ARMv5 / 256 MB | 320×480 |
| **MiniDroid 3.2** | Android 3.2 (Honeycomb, API 13) | `id.neotica.minidroid.honeycomb` | ARMv5 / 512 MB | 1024×600 |
| **MiniDroid 4.0** | Android 4.0.3 (ICS, API 15) | `id.neotica.minidroid.ics` | ARMv7 (`cortex-a8`) / 512 MB | 480×800 |
| **MiniWear** | Android Wear 4.4W.2 (KitKat Wear, API 20) | `id.neotica.minidroid.wear` | ARMv7 (`cortex-a8`) / 512 MB | 320×320 (Round, 240 dpi) |
| **MiniWear 7.1** | Wear OS 7.1 / Android Wear 2.0 (Nougat Wear, API 25) | `id.neotica.minidroid.wear71` | ARMv7 (`cortex-a8`) / 512 MB | 320×320 (Round, 240 dpi) |
| **NeoticaOS 1.6** | [NeoticaOS](https://github.com/neotica-systems/NeoticaOS) 1.6 (Custom AOSP Donut, API 4) | `id.neotica.minidroid.neotica.donut` | ARMv5 / 128 MB | 320×480 |

> **MiniDroid Hub** (`id.neotica.minidroid.hub`) is a lightweight companion launcher that lists all 12 MiniDroid, MiniWear & NeoticaOS flavors, shows each installed flavor's version and update status against the latest release, highlights actively running VMs in real time, and launches any installed flavor in one tap.

## Features

- **12 Side-by-Side Flavors (2007–2017 + NeoticaOS):** Run everything from pre-release Android M3 *Sooner* and Android 1.0 up through Honeycomb tablets, Ice Cream Sandwich, round Android Wear / Wear OS watches, and custom-built **[NeoticaOS](https://github.com/neotica-systems/NeoticaOS)** simultaneously.
- **MiniDroid Hub Launcher:** One home screen for your entire retro fleet with live **Running** indicators, per-flavor version checks, and direct release download links.
- **Built-in [HoloMarket](https://github.com/neotica/HoloMarket):** Pre-installed in `/system/app` (Android 1.5–4.0) and pinned on the Home screen next to Browser.
- **Full Hardware Emulation:** Live **3G internet** over your phone's Wi-Fi/Mobile Data, **44.1 kHz audio**, and **accelerometer/orientation sensors** (with an in-app rotation lock toggle).
- **Expandable Storage:** `512 MB` internal `/data` storage + resizable **256 MB – 2 GB** virtual FAT32 `/sdcard` (`⋮` → *Storage / SD Card Size*).
- **One-Tap APK Installer & Two-Way File Transfer:** Pick a shared folder on your phone, import & install `.apk` files directly into the guest OS, push/pull files live, or browse your shared folder from the guest Browser.
- **Built-in Controls & Utilities:** Large classic **Back / Home / Menu / Recent** hardware keys, an **emulated D-Pad** (docked cleanly under Sooner's portrait display, or toggleable via long-press on `Keys`), **Fullscreen mode** (exit with system Back or edge-swipe gesture), one-tap **PNG Screenshots** (saved to `Pictures/MiniDroid/`), native **MP4 Screen Recording with Guest Audio** (long-press `📷 Shot` or `⋮` → *Start Screen Recording*, saved to `Movies/MiniDroid/`), and a live **Logcat** viewer.
- **Modern Android Support:** Targets Android 16 (`targetSdk 36`) with edge-to-edge display-cutout insets, 16 KB page-size aligned `libqemu.so` for Android 15/16 devices, and signed release APKs with SHA-256 checksums.

## Download

Grab the latest prebuilt Release APKs (plus `MiniDroid-Hub` and `SHA256SUMS.txt`) for `arm64-v8a` Android 9+ devices from the **[GitHub Releases](https://github.com/neotica/MiniDroid/releases)** page.

## Documentation

- **[Architecture & Virtual Hardware](docs/architecture.md)** — QEMU 11.1.3 Goldfish board, `libqemu.so` cross-compilation, QEMUD/VNC/ADB bridges, per-flavor ports, and YAFFS2 ROM patching.
- **[Building From Scratch & CI/CD](docs/building.md)** — Compiling `libqemu.so` and debug/release flavor APKs on macOS/Linux, running unit tests, adding new Android flavors, and GitHub Actions release signing.
- **[Rust Migration Plan (Draft)](docs/rust-migration-plan.md)** — Future plan for incrementally porting Goldfish devices to Rust.

## License

MiniDroid is licensed under the **GNU General Public License v2.0** — see [LICENSE](LICENSE) for full terms and [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) for bundled upstream components (QEMU, AOSP Goldfish, libslirp, GLib, Pixman, etc.).
