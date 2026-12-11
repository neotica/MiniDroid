#!/usr/bin/env bash
set -euo pipefail

FLAVOR="${1:-donut}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APP="$ROOT/android-app"

if [ "$FLAVOR" = "hub" ]; then
    cd "$APP"
    if [ -x "./gradlew" ]; then
        ./gradlew :hub:assembleDebug
    else
        gradle :hub:assembleDebug
    fi
    echo "=== MiniDroid Hub APK ready ==="
    ls -lh "$APP/hub/build/outputs/apk/debug/hub-debug.apk"
    exit 0
fi

FLAVOR_CAP="$(printf '%s' "$FLAVOR" | awk '{print toupper(substr($0,1,1)) substr($0,2)}')"

IMG="$ROOT/images"
ASSETS="$APP/app/src/$FLAVOR/assets/images"
KEYMAPS="$APP/app/src/main/assets/keymaps"
JNILIBS="$APP/app/src/main/jniLibs/arm64-v8a"

if [ ! -f "$ROOT/build-android/out/arm64-v8a/libqemu.so" ]; then
    echo "Building Android arm64-v8a QEMU binary..."
    "$ROOT/scripts/build-android-deps.sh"
    "$ROOT/scripts/build-android-qemu.sh"
fi

mkdir -p "$JNILIBS" "$ASSETS" "$KEYMAPS"
cp "$ROOT/build-android/out/arm64-v8a/libqemu.so" "$JNILIBS/libqemu.so"
if [ ! -f "$KEYMAPS/en-us" ] && [ -f "$ROOT/qemu-11.1.3/pc-bios/keymaps/en-us" ]; then
    cp "$ROOT/qemu-11.1.3/pc-bios/keymaps/en-us" "$KEYMAPS/en-us"
fi

if [ ! -f "$ASSETS/system.img.z" ]; then
    echo "Preparing $FLAVOR guest images into APK assets..."
    "$ROOT/scripts/prepare-rom.sh" "$FLAVOR"
fi

cd "$APP"
TASK="assemble${FLAVOR_CAP}Debug"
if [ -x "./gradlew" ]; then
    ./gradlew "$TASK"
else
    gradle "$TASK"
fi

case "$FLAVOR" in
    wear*) echo "=== MiniWear ($FLAVOR) APK ready ===" ;;
    *)     echo "=== MiniDroid ($FLAVOR) APK ready ===" ;;
esac
ls -lh "$APP/app/build/outputs/apk/$FLAVOR/debug/app-$FLAVOR-debug.apk"
