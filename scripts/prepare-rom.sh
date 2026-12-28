#!/usr/bin/env bash
set -euo pipefail

# Fetches official Android SDK emulator images for a MiniDroid / MiniWear flavor
# (sooner | base | cupcake | donut | eclair | froyo | gingerbread | honeycomb | ics | wear | wear71),
# injects neotica/HoloMarket into YAFFS2 /system images (API 3+), and packs compressed
# images into android-app/app/src/<flavor>/assets/images/.
#
# Usage:
#   ./scripts/prepare-rom.sh sooner
#   ./scripts/prepare-rom.sh base
#   ./scripts/prepare-rom.sh cupcake
#   ./scripts/prepare-rom.sh donut
#   ./scripts/prepare-rom.sh eclair
#   ./scripts/prepare-rom.sh froyo
#   ./scripts/prepare-rom.sh gingerbread
#   ./scripts/prepare-rom.sh honeycomb
#   ./scripts/prepare-rom.sh ics
#   ./scripts/prepare-rom.sh wear
#   ./scripts/prepare-rom.sh wear71

FLAVOR="${1:-donut}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
IMG="$ROOT/images/$FLAVOR"
ASSETS="$ROOT/android-app/app/src/$FLAVOR/assets/images"
HOLOMARKET_REPO="${HOLOMARKET_REPO:-neotica/HoloMarket}"
HOLOMARKET_TAG="${HOLOMARKET_TAG:-latest}"

SDK_URLS=()
HEAP_SIZE=""
SKIP_HOLOMARKET=0
case "$FLAVOR" in
    sooner)
        SDK_URLS=(
            "https://archive.org/download/android_1.x_sdk_archive/Android%201.0/m3-rc37/android_sdk_windows_m3-rc37a.zip"
            "https://archive.org/download/android_1.x_sdk_archive/Android%201.0/m3-rc22/android_sdk_linux_m3-rc22a.zip"
            "https://archive.org/download/android_1.x_sdk_archive/Android%201.0/m3-rc20/android_sdk_linux_m3-rc20a.zip"
        )
        SDK_ZIP="$IMG/android_sdk_m3-rc37a.zip"
        DEFAULT_SCREEN=0
        SKIP_HOLOMARKET=1
        ;;
    base)
        SDK_URLS=(
            "https://archive.org/download/android_1.x_sdk_archive/Android%201.0/1.0_r2/android-sdk-linux_x86-1.0_r2.zip"
            "https://archive.org/download/android_1.x_sdk_archive/Android%201.0/1.0_r1/android-sdk-linux_x86-1.0_r1.zip"
        )
        SDK_ZIP="$IMG/android-sdk-linux_x86-1.0_r2.zip"
        DEFAULT_SCREEN=1
        SKIP_HOLOMARKET=1
        ;;
    cupcake)
        SDK_URLS=(
            "https://dl.google.com/android/repository/android-1.5_r04-linux.zip"
            "https://dl.google.com/android/repository/android-1.5_r03-linux.zip"
        )
        SDK_ZIP="$IMG/android-1.5_r04-linux.zip"
        DEFAULT_SCREEN=1
        ;;
    donut)
        SDK_URLS=(
            "https://dl.google.com/android/repository/android-1.6_r03-linux.zip"
        )
        SDK_ZIP="$IMG/android-1.6_r03-linux.zip"
        DEFAULT_SCREEN=1
        ;;
    eclair)
        SDK_URLS=(
            "https://dl.google.com/android/repository/android-2.1_r03-linux.zip"
            "https://dl.google.com/android/repository/android-2.1_r02-linux.zip"
            "https://dl.google.com/android/repository/android-2.1_r03.zip"
        )
        SDK_ZIP="$IMG/android-2.1_r03-linux.zip"
        DEFAULT_SCREEN=2
        HEAP_SIZE="24m"
        ;;
    froyo)
        SDK_URLS=(
            "https://dl.google.com/android/repository/android-2.2_r03-linux.zip"
            "https://dl.google.com/android/repository/android-2.2_r02-linux.zip"
        )
        SDK_ZIP="$IMG/android-2.2_r03-linux.zip"
        DEFAULT_SCREEN=2
        HEAP_SIZE="24m"
        ;;
    gingerbread)
        SDK_URLS=(
            "https://dl.google.com/android/repository/android-2.3.3_r02-linux.zip"
            "https://dl.google.com/android/repository/android-2.3.3_r01-linux.zip"
        )
        SDK_ZIP="$IMG/android-2.3.3_r02-linux.zip"
        DEFAULT_SCREEN=2
        HEAP_SIZE="24m"
        ;;
    honeycomb)
        SDK_URLS=(
            "https://dl.google.com/android/repository/android-3.2_r01-linux.zip"
            "https://dl.google.com/android/repository/android-3.2_r01.zip"
        )
        SDK_ZIP="$IMG/android-3.2_r01-linux.zip"
        DEFAULT_SCREEN=2
        HEAP_SIZE="48m"
        ;;
    ics)
        SDK_URLS=(
            "https://dl.google.com/android/repository/sys-img/android/sysimg_armv7a-15_r02.zip"
            "https://dl.google.com/android/repository/sys-img/android/sysimg_armv7a-15_r03.zip"
        )
        SDK_ZIP="$IMG/sysimg_armv7a-15.zip"
        DEFAULT_SCREEN=2
        HEAP_SIZE="48m"
        ;;
    wear)
        SDK_URLS=(
            "https://dl.google.com/android/repository/sys-img/android-wear/armeabi-v7a-20_r04.zip"
            "https://dl.google.com/android/repository/sys-img/android-wear/sysimg_wear_arm-20_r04.zip"
        )
        SDK_ZIP="$IMG/armeabi-v7a-20_r04.zip"
        DEFAULT_SCREEN=0
        HEAP_SIZE="48m"
        SKIP_HOLOMARKET=1
        ;;
    wear71)
        SDK_URLS=(
            "https://dl.google.com/android/repository/sys-img/android-wear/armeabi-v7a-25_r03.zip"
        )
        SDK_ZIP="$IMG/armeabi-v7a-25_r03.zip"
        DEFAULT_SCREEN=0
        HEAP_SIZE="48m"
        SKIP_HOLOMARKET=1
        ;;
    *)
        echo "Unsupported flavor: $FLAVOR (supported: sooner, base, cupcake, donut, eclair, froyo, gingerbread, honeycomb, ics, wear, wear71)" >&2
        exit 1
        ;;
esac

mkdir -p "$IMG" "$ASSETS"

# 1. Fetch official Android SDK emulator images
if [ ! -f "$IMG/system-stock.img" ] || [ ! -f "$IMG/kernel-qemu" ] || [ ! -f "$IMG/ramdisk.img" ] || [ ! -f "$IMG/userdata.img" ]; then
    if [ ! -f "$SDK_ZIP" ]; then
        downloaded=0
        for url in "${SDK_URLS[@]}"; do
            echo "=== Downloading $FLAVOR SDK image ($url) ==="
            if curl -fSL -o "$SDK_ZIP.tmp" "$url"; then
                mv "$SDK_ZIP.tmp" "$SDK_ZIP"
                downloaded=1
                break
            fi
            rm -f "$SDK_ZIP.tmp"
        done
        if [ "$downloaded" -ne 1 ]; then
            echo "Failed to download SDK archive for flavor: $FLAVOR" >&2
            exit 1
        fi
    fi
    echo "=== Extracting stock $FLAVOR images ==="
    # Matches both */images/* (API 4-13 platform zips) and armeabi-v7a/* (API 15+ sysimg zips)
    unzip -oj "$SDK_ZIP" "*/kernel-qemu" "*/ramdisk.img" "*/system.img" "*/userdata.img" -d "$IMG"
    cp "$IMG/system.img" "$IMG/system-stock.img"
fi

# 2. Fetch HoloMarket APK from GitHub Releases (only for YAFFS2 phone/tablet flavors)
SYS_BYTES="$(wc -c < "$IMG/system-stock.img" | tr -d ' ')"
IS_EXT4="$(python3 -c '
import sys
with open(sys.argv[1], "rb") as f:
    f.seek(1024 + 56)
    print(1 if f.read(2) == b"\x53\xef" else 0)
' "$IMG/system-stock.img")"

if [ "$SKIP_HOLOMARKET" -eq 0 ] && [ "$IS_EXT4" -eq 0 ] && [ $((SYS_BYTES % 2112)) -eq 0 ]; then
    APK_PATH="${HOLOMARKET_APK:-$ROOT/images/HoloMarket.apk}"
    if [ -z "${HOLOMARKET_APK:-}" ]; then
        echo "=== Resolving HoloMarket APK from $HOLOMARKET_REPO ($HOLOMARKET_TAG) ==="
        if [ "$HOLOMARKET_TAG" = "latest" ]; then
            API_URL="https://api.github.com/repos/$HOLOMARKET_REPO/releases/latest"
        else
            API_URL="https://api.github.com/repos/$HOLOMARKET_REPO/releases/tags/$HOLOMARKET_TAG"
        fi

        AUTH_HEADER=()
        if [ -n "${GITHUB_TOKEN:-}" ]; then
            AUTH_HEADER=(-H "Authorization: Bearer $GITHUB_TOKEN")
        fi

        RELEASE_JSON="$(curl -fsSL "${AUTH_HEADER[@]}" -H "Accept: application/vnd.github+json" "$API_URL")"
        APK_URL="$(printf '%s' "$RELEASE_JSON" | python3 -c '
import json, sys
rel = json.load(sys.stdin)
apks = [a for a in rel.get("assets", []) if a.get("name", "").endswith(".apk")]
if not apks:
    sys.exit(1)
print(apks[0]["browser_download_url"])
')"
        APK_NAME="$(printf '%s' "$RELEASE_JSON" | python3 -c '
import json, sys
rel = json.load(sys.stdin)
apks = [a for a in rel.get("assets", []) if a.get("name", "").endswith(".apk")]
print(apks[0]["name"])
')"
        echo "Downloading $APK_NAME from $APK_URL ..."
        curl -fSL "${AUTH_HEADER[@]}" -o "$APK_PATH.tmp" "$APK_URL"
        mv "$APK_PATH.tmp" "$APK_PATH"
    fi

    # 3. Inject HoloMarket + English locale + Home shortcut into YAFFS2 system.img
    echo "=== Baking HoloMarket into $FLAVOR YAFFS2 system.img ($SYS_BYTES bytes, screen=$DEFAULT_SCREEN, heap=${HEAP_SIZE:-default}) ==="
    EXTRA_ARGS=()
    if [ -n "$HEAP_SIZE" ]; then
        EXTRA_ARGS+=(--heapsize "$HEAP_SIZE")
    fi
    python3 "$ROOT/scripts/inject-system-apk.py" \
        "$IMG/system-stock.img" \
        "$APK_PATH" \
        "$IMG/system.img" \
        HoloMarket.apk \
        --screen "$DEFAULT_SCREEN" \
        "${EXTRA_ARGS[@]}"
else
    echo "=== Using stock $FLAVOR system.img ($SYS_BYTES bytes, ext4=$IS_EXT4) ==="
    cp "$IMG/system-stock.img" "$IMG/system.img"
fi

# 4. Pack into flavor assets (patch ramdisk init.rc alignment 4 -> 2 so ARMv5 unaligned
#    loads like Android 3.2 libnativehelper Memory.peekInt are fixed up instead of SIGBUS)
echo "=== Packing $FLAVOR assets into $ASSETS ==="
cp "$IMG/kernel-qemu" "$ASSETS/"
python3 - "$IMG/ramdisk.img" "$ASSETS/ramdisk.img" "$FLAVOR" <<'PY'
import gzip, sys
src, dst, flavor = sys.argv[1], sys.argv[2], sys.argv[3]
raw = gzip.decompress(open(src, "rb").read())
needle = b"write /proc/cpu/alignment 4"
repl = b"write /proc/cpu/alignment 2"
count = raw.count(needle)
if count:
    raw = raw.replace(needle, repl)
    print(f"Patched ramdisk.img: /proc/cpu/alignment 4 -> 2 ({count} occurrence(s))")
else:
    print("Note: ramdisk.img did not contain 'write /proc/cpu/alignment 4'; kept as-is")
if flavor == "wear71":
    sec_old, sec_new = b"ro.secure=1", b"ro.secure=0"
    sec_count = raw.count(sec_old)
    if sec_count:
        raw = raw.replace(sec_old, sec_new)
        print(f"Patched ramdisk.img: ro.secure=1 -> 0 ({sec_count} occurrence(s))")
with open(dst, "wb") as f:
    f.write(gzip.compress(raw, compresslevel=6))
PY
gzip -6 -c "$IMG/system.img" > "$ASSETS/system.img.z"
gzip -6 -c "$IMG/userdata.img" > "$ASSETS/userdata.img.z"

# For ext4-based guests (e.g. Android Wear 4.4W), bundle a clean Linux-3.4-compatible
# ext4 cache.img.z so fstab.goldfish mounts /cache cleanly on first boot.
if [ "$IS_EXT4" -eq 1 ]; then
    MKE2FS_BIN=""
    for cand in mke2fs /sbin/mke2fs /usr/sbin/mke2fs /opt/homebrew/opt/e2fsprogs/sbin/mke2fs /usr/local/opt/e2fsprogs/sbin/mke2fs; do
        if command -v "$cand" >/dev/null 2>&1 || [ -x "$cand" ]; then
            MKE2FS_BIN="$cand"
            break
        fi
    done
    rm -f "$IMG/cache.img"
    if [ -n "$MKE2FS_BIN" ]; then
        echo "=== Formatting 64 MB ext4 cache.img for $FLAVOR ($MKE2FS_BIN) ==="
        python3 -c 'open(__import__("sys").argv[1], "wb").truncate(64 * 1024 * 1024)' "$IMG/cache.img"
        "$MKE2FS_BIN" -q -t ext4 -b 4096 \
            -O ^metadata_csum,^64bit,^orphan_file,^flex_bg,^huge_file,^dir_nlink,^extra_isize \
            -E lazy_itable_init=0,lazy_journal_init=0 \
            -F "$IMG/cache.img"
    else
        echo "=== mke2fs not found; reusing stock empty ext4 userdata.img as cache.img ==="
        cp "$IMG/userdata.img" "$IMG/cache.img"
    fi
    gzip -6 -c "$IMG/cache.img" > "$ASSETS/cache.img.z"
fi

# Write content fingerprint so ImageInstaller automatically refreshes system/ramdisk/kernel
# on APK upgrade whenever a newer ROM or HoloMarket build is bundled.
python3 - "$ASSETS" "$FLAVOR" <<'PY'
import hashlib, os, sys
assets_dir, flavor = sys.argv[1], sys.argv[2]
h = hashlib.sha256()
for name in ("kernel-qemu", "ramdisk.img", "system.img.z"):
    with open(os.path.join(assets_dir, name), "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
fp = f"{flavor}:{h.hexdigest()[:16]}"
with open(os.path.join(assets_dir, "rom.fingerprint"), "w", encoding="utf-8") as f:
    f.write(fp + "\n")
print(f"Wrote rom.fingerprint: {fp}")
PY

ls -lh "$ASSETS"
