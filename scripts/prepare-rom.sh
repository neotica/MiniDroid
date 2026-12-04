#!/usr/bin/env bash
set -euo pipefail

# Fetches official Android SDK emulator images for a MiniDroid flavor
# (donut | froyo | gingerbread | honeycomb | ics), fetches the latest
# neotica/HoloMarket APK, injects it into /system/app/HoloMarket.apk with
# English default locale & Home screen shortcut, and packs compressed images
# into android-app/app/src/<flavor>/assets/images/.
#
# Usage:
#   ./scripts/prepare-rom.sh donut
#   ./scripts/prepare-rom.sh froyo
#   ./scripts/prepare-rom.sh gingerbread
#   ./scripts/prepare-rom.sh honeycomb
#   ./scripts/prepare-rom.sh ics

FLAVOR="${1:-donut}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
IMG="$ROOT/images/$FLAVOR"
ASSETS="$ROOT/android-app/app/src/$FLAVOR/assets/images"
HOLOMARKET_REPO="${HOLOMARKET_REPO:-neotica/HoloMarket}"
HOLOMARKET_TAG="${HOLOMARKET_TAG:-latest}"

SDK_URLS=()
HEAP_SIZE=""
case "$FLAVOR" in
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
    *)
        echo "Unsupported flavor: $FLAVOR (supported: cupcake, donut, eclair, froyo, gingerbread, honeycomb, ics)" >&2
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

# 2. Fetch HoloMarket APK from GitHub Releases (unless HOLOMARKET_APK is provided)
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
SYS_BYTES="$(wc -c < "$IMG/system-stock.img" | tr -d ' ')"
if [ $((SYS_BYTES % 2112)) -eq 0 ]; then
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
    echo "=== Warning: $FLAVOR system.img ($SYS_BYTES bytes) is not 2048+64B YAFFS2; using stock system.img ==="
    cp "$IMG/system-stock.img" "$IMG/system.img"
fi

# 4. Pack into flavor assets (patch ramdisk init.rc alignment 4 -> 2 so ARMv5 unaligned
#    loads like Android 3.2 libnativehelper Memory.peekInt are fixed up instead of SIGBUS)
echo "=== Packing $FLAVOR assets into $ASSETS ==="
cp "$IMG/kernel-qemu" "$ASSETS/"
python3 - "$IMG/ramdisk.img" "$ASSETS/ramdisk.img" <<'PY'
import gzip, sys
src, dst = sys.argv[1], sys.argv[2]
raw = gzip.decompress(open(src, "rb").read())
needle = b"write /proc/cpu/alignment 4"
repl = b"write /proc/cpu/alignment 2"
count = raw.count(needle)
if count:
    raw = raw.replace(needle, repl)
    print(f"Patched ramdisk.img: /proc/cpu/alignment 4 -> 2 ({count} occurrence(s))")
else:
    print("Note: ramdisk.img did not contain 'write /proc/cpu/alignment 4'; kept as-is")
with open(dst, "wb") as f:
    f.write(gzip.compress(raw, compresslevel=6))
PY
gzip -6 -c "$IMG/system.img" > "$ASSETS/system.img.z"
gzip -6 -c "$IMG/userdata.img" > "$ASSETS/userdata.img.z"
ls -lh "$ASSETS"
