#!/usr/bin/env bash
set -euo pipefail

FLAVOR="${1:-donut}"
BUILD_TYPE="${2:-debug}"
case "$BUILD_TYPE" in
    debug)   BUILD_TYPE_CAP="Debug" ;;
    release) BUILD_TYPE_CAP="Release" ;;
    *)
        echo "Unsupported build type: $BUILD_TYPE (expected 'debug' or 'release')" >&2
        exit 1
        ;;
esac

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APP="$ROOT/android-app"

if [ "$FLAVOR" = "hub" ]; then
    cd "$APP"
    TASK=":hub:assemble${BUILD_TYPE_CAP}"
    if [ -x "./gradlew" ]; then
        ./gradlew "$TASK"
    else
        gradle "$TASK"
    fi
    echo "=== MiniDroid Hub ($BUILD_TYPE) APK ready ==="
    ls -lh "$APP/hub/build/outputs/apk/$BUILD_TYPE/hub-$BUILD_TYPE.apk"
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
    case "$FLAVOR" in
        neotica*) "$ROOT/scripts/prepare-neotica-rom.sh" "$FLAVOR" ;;
        *)        "$ROOT/scripts/prepare-rom.sh" "$FLAVOR" ;;
    esac
fi

cd "$APP"
TASK="assemble${FLAVOR_CAP}${BUILD_TYPE_CAP}"
if [ -x "./gradlew" ]; then
    ./gradlew "$TASK"
else
    gradle "$TASK"
fi

case "$FLAVOR" in
    wear*)    echo "=== MiniWear ($FLAVOR, $BUILD_TYPE) APK ready ===" ;;
    neotica*) echo "=== NeoticaOS ($FLAVOR, $BUILD_TYPE) APK ready ===" ;;
    *)        echo "=== MiniDroid ($FLAVOR, $BUILD_TYPE) APK ready ===" ;;
esac
ls -lh "$APP/app/build/outputs/apk/$FLAVOR/$BUILD_TYPE/app-$FLAVOR-$BUILD_TYPE.apk"
