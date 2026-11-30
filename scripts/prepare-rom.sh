#!/usr/bin/env bash
set -euo pipefail

# Fetches official Android SDK emulator images for a MiniDroid flavor (donut | froyo),
# fetches the latest neotica/HoloMarket APK, injects it into /system/app/HoloMarket.apk
# with a Home screen shortcut, and packs compressed images into
# android-app/app/src/<flavor>/assets/images/.
#
# Usage:
#   ./scripts/prepare-rom.sh donut
#   ./scripts/prepare-rom.sh froyo

FLAVOR="${1:-donut}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
IMG="$ROOT/images/$FLAVOR"
ASSETS="$ROOT/android-app/app/src/$FLAVOR/assets/images"
HOLOMARKET_REPO="${HOLOMARKET_REPO:-neotica/HoloMarket}"
HOLOMARKET_TAG="${HOLOMARKET_TAG:-latest}"

case "$FLAVOR" in
    donut)
        SDK_URL="https://dl.google.com/android/repository/android-1.6_r03-linux.zip"
        SDK_ZIP="$IMG/android-1.6_r03-linux.zip"
        DEFAULT_SCREEN=1
        ;;
    froyo)
        SDK_URL="https://dl.google.com/android/repository/android-2.2_r03-linux.zip"
        SDK_ZIP="$IMG/android-2.2_r03-linux.zip"
        DEFAULT_SCREEN=2
        ;;
    honeycomb)
        SDK_URL="https://dl.google.com/android/repository/android-3.2_r01-linux.zip"
        SDK_ZIP="$IMG/android-3.2_r01-linux.zip"
        DEFAULT_SCREEN=2
        ;;
    *)
        echo "Unsupported flavor: $FLAVOR (supported: donut, froyo, honeycomb)" >&2
        exit 1
        ;;
esac

mkdir -p "$IMG" "$ASSETS"

# 1. Fetch official Android SDK emulator images
if [ ! -f "$IMG/system-stock.img" ] || [ ! -f "$IMG/kernel-qemu" ] || [ ! -f "$IMG/ramdisk.img" ] || [ ! -f "$IMG/userdata.img" ]; then
    if [ ! -f "$SDK_ZIP" ]; then
        echo "=== Downloading $FLAVOR SDK image ($SDK_URL) ==="
        curl -fSL -o "$SDK_ZIP.tmp" "$SDK_URL"
        mv "$SDK_ZIP.tmp" "$SDK_ZIP"
    fi
    echo "=== Extracting stock $FLAVOR images ==="
    unzip -oj "$SDK_ZIP" "*/images/kernel-qemu" "*/images/ramdisk.img" "*/images/system.img" "*/images/userdata.img" -d "$IMG"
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

# 3. Inject HoloMarket into /system/app/HoloMarket.apk + Home screen shortcut
echo "=== Baking HoloMarket into $FLAVOR system.img (default screen=$DEFAULT_SCREEN) ==="
python3 "$ROOT/scripts/inject-system-apk.py" \
    "$IMG/system-stock.img" \
    "$APK_PATH" \
    "$IMG/system.img" \
    HoloMarket.apk \
    --screen "$DEFAULT_SCREEN"

# 4. Pack into flavor assets
echo "=== Packing $FLAVOR assets into $ASSETS ==="
cp "$IMG/kernel-qemu" "$IMG/ramdisk.img" "$ASSETS/"
gzip -6 -c "$IMG/system.img" > "$ASSETS/system.img.z"
gzip -6 -c "$IMG/userdata.img" > "$ASSETS/userdata.img.z"
ls -lh "$ASSETS"
