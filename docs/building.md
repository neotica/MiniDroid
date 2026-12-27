# Building MiniDroid From Scratch

MiniDroid's native build scripts support both **macOS (Apple Silicon)** and **Linux (`x86_64`, e.g. Ubuntu 24.04 / GitHub Actions)**.

## Prerequisites

- **Android NDK r27+** (`ANDROID_NDK_HOME` set, or installed under `~/Library/Android/sdk/ndk/`)
- **Android SDK** (API 36 compileSdk) & **JDK 21**
- **Gradle 8.14+**
- **Host build tools:** `meson >= 1.5.0`, `ninja`, `pkg-config`, `python3`, `bison`, `flex`, `autoconf`, `automake`, `libtool`, `curl`, `unzip`

On macOS:
```bash
brew install meson ninja pkg-config
```

On Ubuntu 24.04:
```bash
sudo apt-get install -y ninja-build pkg-config bison flex autoconf automake libtool \
  python3-packaging python3-venv python3-pip xz-utils curl unzip
python3 -m pip install --user --break-system-packages 'meson>=1.5.0'
```

---

## 1. Build the Android `arm64-v8a` QEMU Binary (`libqemu.so`)

```bash
./scripts/fetch-android-deps.sh
./scripts/build-android-deps.sh
./scripts/build-android-qemu.sh
```

This downloads QEMU 11.1.3 (if not already present), applies the Goldfish board and Android NDK patches, links with 16 KB ELF page alignment (`-Wl,-z,max-page-size=16384`), and outputs `build-android/out/arm64-v8a/libqemu.so`.

---

## 2. Build a Flavor APK (Debug or Release)

```bash
./scripts/build-apk.sh sooner      # Android M3 (Sooner) -> id.neotica.minidroid.sooner
./scripts/build-apk.sh base        # Android 1.0 (Base) -> id.neotica.minidroid.base
./scripts/build-apk.sh cupcake     # Android 1.5 -> id.neotica.minidroid.cupcake
./scripts/build-apk.sh donut       # Android 1.6 -> id.neotica.minidroid.donut
./scripts/build-apk.sh eclair      # Android 2.1 -> id.neotica.minidroid.eclair
./scripts/build-apk.sh froyo       # Android 2.2 -> id.neotica.minidroid.froyo
./scripts/build-apk.sh gingerbread # Android 2.3 -> id.neotica.minidroid.gingerbread
./scripts/build-apk.sh honeycomb   # Android 3.2 -> id.neotica.minidroid.honeycomb
./scripts/build-apk.sh ics         # Android 4.0 -> id.neotica.minidroid.ics
./scripts/build-apk.sh wear        # Android Wear 4.4W (MiniWear) -> id.neotica.minidroid.wear
./scripts/build-apk.sh wear71      # Wear OS 7.1 (MiniWear 7.1) -> id.neotica.minidroid.wear71
./scripts/build-apk.sh hub         # MiniDroid Hub launcher -> id.neotica.minidroid.hub
```

Pass `release` as an optional second argument to build a non-debuggable Release APK (signed with `MINIDROID_KEYSTORE_PATH` if configured, or the local debug keystore otherwise):

```bash
./scripts/build-apk.sh donut release
./scripts/build-apk.sh hub release
```

`scripts/build-apk.sh` automatically invokes `scripts/prepare-rom.sh <flavor>` if that flavor's ROM images aren't packed yet (downloading Google's official SDK image + latest `neotica/HoloMarket` release APK and injecting HoloMarket into `system.img`).

Run the JUnit unit test suite for both `:app` and `:hub`:
```bash
gradle -p android-app :app:testDonutDebugUnitTest :hub:testDebugUnitTest
```

Install on an `arm64-v8a` Android 9+ phone:
```bash
adb install -r android-app/app/build/outputs/apk/donut/debug/app-donut-debug.apk
adb install -r android-app/app/build/outputs/apk/froyo/debug/app-froyo-debug.apk
adb install -r android-app/app/build/outputs/apk/honeycomb/debug/app-honeycomb-debug.apk
```

---

## 3. Optional: Build & Run Natively on macOS

```bash
brew install meson ninja libslirp dtc glib pixman
curl -fSL -o qemu-11.1.3.tar.xz https://download.qemu.org/qemu-11.1.3.tar.xz
tar -xf qemu-11.1.3.tar.xz
./scripts/apply-goldfish.sh ./qemu-11.1.3
mkdir -p build-mac && cd build-mac
../qemu-11.1.3/configure --target-list=arm-softmmu --enable-fdt=system --enable-tcg --enable-vnc --enable-slirp --enable-cocoa
ninja qemu-system-arm
cd .. && ./scripts/run-mac.sh
```

---

## 4. Adding a New Guest Flavor & Bumping Versions

- Both `:app` and `:hub` share a single version definition in `android-app/gradle.properties` (`MINIDROID_VERSION_CODE` and `MINIDROID_VERSION_NAME`).
- To add a new flavor:
  1. Add a flavor block in `android-app/app/build.gradle.kts` under `productFlavors` with a unique `applicationIdSuffix` and `GUEST_PORT_OFFSET` (spaced by at least `10`).
  2. Register the flavor in `android-app/hub/src/main/java/id/neotica/minidroid/hub/MiniDroidCatalog.kt` and `android-app/hub/src/main/AndroidManifest.xml` (`<queries>`).
  3. Add the flavor's SDK zip URL and default Home screen index in `scripts/prepare-rom.sh`.
  4. Add the flavor name to `strategy.matrix.flavor` in `.github/workflows/ci.yml` and `.github/workflows/release.yml`.
  5. Build with `./scripts/build-apk.sh <flavor>`.

---

## 5. GitHub Actions CI/CD & Persistent Release Signing

- **`.github/workflows/ci.yml`** runs on pushes/PRs to `main`, executes the JUnit unit test suite, and builds all 13 flavor APKs (11 classic SDK flavors + `neoticaDonut` & `neoticaFroyo` from [`neotica-systems/NeoticaOS`](https://github.com/neotica-systems/NeoticaOS)) + Hub as workflow artifacts (caching `libqemu.so` across runs).
- **`.github/workflows/release.yml`** runs on pushing any tag matching `v*`, runs the unit tests, builds signed **Release** APKs for all 13 flavors (including `NeoticaOS-1.6-<tag>-arm64-v8a.apk` and `NeoticaOS-2.2-<tag>-arm64-v8a.apk`) + MiniDroid Hub, and publishes them with `SHA256SUMS.txt` to GitHub Releases.
- **`.github/workflows/neotica-firmware-donut.yml`** and **`.github/workflows/neotica-firmware-froyo.yml`** are optional manual workflows (`workflow_dispatch`) for testing or building standalone `NeoticaOS 1.6` or `NeoticaOS 2.2` APKs against a specific [`neotica-systems/NeoticaOS`](https://github.com/neotica-systems/NeoticaOS) release tag independently of a full MiniDroid release.

To keep the APK signing certificate identical across CI runs (so updates install cleanly over previous versions without *"App not installed"*), generate a keystore once:
```bash
keytool -genkeypair -v -keystore minidroid.jks -alias minidroid \
  -keyalg RSA -keysize 2048 -validity 10000
base64 -i minidroid.jks
```
Then add these 4 GitHub Repository Secrets under **Settings → Secrets and variables → Actions**:
- `SIGNING_KEYSTORE_BASE64`
- `SIGNING_KEYSTORE_PASSWORD`
- `SIGNING_KEY_ALIAS`
- `SIGNING_KEY_PASSWORD`
