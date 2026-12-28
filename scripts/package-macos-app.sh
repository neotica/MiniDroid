#!/usr/bin/env bash
set -euo pipefail

# Builds MiniDroidCore.xcframework (if needed), compiles the native SwiftUI macOS app,
# assembles MiniDroid.app with bundled Goldfish qemu-system-arm + dylibs + device skins,
# and creates a distributable MiniDroid-<version>-macos-<arch>.dmg.

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ARCH="$(uname -m)"
APP_DIR="$ROOT/macos-app"
QEMU_DIST="$ROOT/build-macos/out/$ARCH"
DIST="$ROOT/dist-macos"
APP_BUNDLE="$DIST/MiniDroid.app"

VERSION_NAME="${1:-$(grep '^MINIDROID_VERSION_NAME=' "$ROOT/android-app/gradle.properties" | cut -d= -f2)}"
BUNDLE_SHORT_VERSION="${VERSION_NAME#v}"
VERSION_CODE="$(grep '^MINIDROID_VERSION_CODE=' "$ROOT/android-app/gradle.properties" | cut -d= -f2)"

if [ "$(uname -s)" != "Darwin" ]; then
    echo "ERROR: scripts/package-macos-app.sh must be run on macOS." >&2
    exit 1
fi

if [ ! -x "$QEMU_DIST/MacOS/qemu-system-arm" ]; then
    echo "=== Building macOS Goldfish QEMU first ==="
    "$ROOT/scripts/build-macos-qemu.sh"
fi

# 1. Build & stage MiniDroidCore.xcframework
XCF_SRC="$ROOT/android-app/shared/build/XCFrameworks/release/MiniDroidCore.xcframework"
XCF_DST="$APP_DIR/Frameworks/MiniDroidCore.xcframework"
if [ ! -d "$XCF_SRC" ] || [ "${REBUILD_XCF:-1}" = "1" ]; then
    echo "=== Building MiniDroidCore.xcframework ==="
    gradle -p "$ROOT/android-app" :shared:assembleMiniDroidCoreReleaseXCFramework --no-daemon
fi
rm -rf "$XCF_DST"
mkdir -p "$APP_DIR/Frameworks"
cp -R "$XCF_SRC" "$XCF_DST"

# 2. Build native SwiftUI executable
echo "=== Building MiniDroid SwiftUI macOS executable ($ARCH) ==="
swift build -c release --package-path "$APP_DIR"
BIN_PATH="$(swift build -c release --package-path "$APP_DIR" --show-bin-path)/MiniDroidMac"
if [ ! -x "$BIN_PATH" ]; then
    echo "ERROR: Built Swift binary not found at $BIN_PATH" >&2
    exit 1
fi

# 3. Assemble MiniDroid.app bundle
echo "=== Assembling $APP_BUNDLE ==="
rm -rf "$APP_BUNDLE"
mkdir -p \
    "$APP_BUNDLE/Contents/MacOS" \
    "$APP_BUNDLE/Contents/Frameworks" \
    "$APP_BUNDLE/Contents/Resources/skins" \
    "$APP_BUNDLE/Contents/Resources/keymaps"

cp "$BIN_PATH" "$APP_BUNDLE/Contents/MacOS/MiniDroid"
chmod 755 "$APP_BUNDLE/Contents/MacOS/MiniDroid"

cp "$QEMU_DIST/MacOS/qemu-system-arm" "$APP_BUNDLE/Contents/MacOS/qemu-system-arm"
chmod 755 "$APP_BUNDLE/Contents/MacOS/qemu-system-arm"
cp -R "$QEMU_DIST/Frameworks/." "$APP_BUNDLE/Contents/Frameworks/"
cp -R "$QEMU_DIST/share/qemu/keymaps/." "$APP_BUNDLE/Contents/Resources/keymaps/" 2>/dev/null || true

# Copy shared device skin PNGs (HTC Dream Black & White) and ext4 /cache template
cp "$ROOT/android-app/app/src/main/assets/skins/"*.png "$APP_BUNDLE/Contents/Resources/skins/"
if [ -f "$APP_DIR/Resources/ext4-cache-64m.img.gz" ]; then
    cp "$APP_DIR/Resources/ext4-cache-64m.img.gz" "$APP_BUNDLE/Contents/Resources/"
fi

# Build multi-resolution macOS AppIcon.icns from 1024x1024 AppIcon.png
ICON_PNG="$APP_DIR/Resources/AppIcon.png"
ICON_PLIST_ENTRY=""
if [ -f "$ICON_PNG" ]; then
    echo "=== Generating AppIcon.icns ==="
    ICONSET="$DIST/AppIcon.iconset"
    rm -rf "$ICONSET"
    mkdir -p "$ICONSET"
    sips -z 16 16     "$ICON_PNG" --out "$ICONSET/icon_16x16.png" >/dev/null
    sips -z 32 32     "$ICON_PNG" --out "$ICONSET/icon_16x16@2x.png" >/dev/null
    sips -z 32 32     "$ICON_PNG" --out "$ICONSET/icon_32x32.png" >/dev/null
    sips -z 64 64     "$ICON_PNG" --out "$ICONSET/icon_32x32@2x.png" >/dev/null
    sips -z 128 128   "$ICON_PNG" --out "$ICONSET/icon_128x128.png" >/dev/null
    sips -z 256 256   "$ICON_PNG" --out "$ICONSET/icon_128x128@2x.png" >/dev/null
    sips -z 256 256   "$ICON_PNG" --out "$ICONSET/icon_256x256.png" >/dev/null
    sips -z 512 512   "$ICON_PNG" --out "$ICONSET/icon_256x256@2x.png" >/dev/null
    sips -z 512 512   "$ICON_PNG" --out "$ICONSET/icon_512x512.png" >/dev/null
    cp "$ICON_PNG"    "$ICONSET/icon_512x512@2x.png"
    iconutil -c icns "$ICONSET" -o "$APP_BUNDLE/Contents/Resources/AppIcon.icns"
    rm -rf "$ICONSET"
    ICON_PLIST_ENTRY="    <key>CFBundleIconFile</key>
    <string>AppIcon</string>"
fi

# Write Info.plist
cat > "$APP_BUNDLE/Contents/Info.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDevelopmentRegion</key>
    <string>en</string>
    <key>CFBundleExecutable</key>
    <string>MiniDroid</string>
${ICON_PLIST_ENTRY}
    <key>CFBundleIdentifier</key>
    <string>id.neotica.minidroid.macos</string>
    <key>CFBundleInfoDictionaryVersion</key>
    <string>6.0</string>
    <key>CFBundleName</key>
    <string>MiniDroid</string>
    <key>CFBundleDisplayName</key>
    <string>MiniDroid</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>${BUNDLE_SHORT_VERSION}</string>
    <key>CFBundleVersion</key>
    <string>${VERSION_CODE}</string>
    <key>LSMinimumSystemVersion</key>
    <string>14.0</string>
    <key>NSHighResolutionCapable</key>
    <true/>
    <key>NSPrincipalClass</key>
    <string>NSApplication</string>
</dict>
</plist>
EOF

# Ad-hoc codesign bundle inside-out (or Developer ID if APPLE_SIGN_IDENTITY is provided)
SIGN_ID="${APPLE_SIGN_IDENTITY:--}"
echo "=== Signing MiniDroid.app (identity: $SIGN_ID) ==="
for dylib in "$APP_BUNDLE/Contents/Frameworks/"*.dylib; do
    [ -f "$dylib" ] && codesign --force --sign "$SIGN_ID" "$dylib"
done
codesign --force --sign "$SIGN_ID" "$APP_BUNDLE/Contents/MacOS/qemu-system-arm"
codesign --force --sign "$SIGN_ID" "$APP_BUNDLE/Contents/MacOS/MiniDroid"
codesign --force --sign "$SIGN_ID" "$APP_BUNDLE"
codesign --verify --deep --strict "$APP_BUNDLE"

# 4. Create distributable .dmg with Applications drag-install link
DMG_STAGE="$DIST/dmg-stage"
rm -rf "$DMG_STAGE"
mkdir -p "$DMG_STAGE"
cp -R "$APP_BUNDLE" "$DMG_STAGE/MiniDroid.app"
ln -s /Applications "$DMG_STAGE/Applications"

DMG_OUT="$DIST/MiniDroid-${VERSION_NAME}-macos-${ARCH}.dmg"
rm -f "$DMG_OUT"
echo "=== Creating $DMG_OUT ==="
hdiutil create \
    -volname "MiniDroid ${VERSION_NAME}" \
    -srcfolder "$DMG_STAGE" \
    -ov \
    -format UDZO \
    "$DMG_OUT"
rm -rf "$DMG_STAGE"

(cd "$DIST" && shasum -a 256 "$(basename "$DMG_OUT")" > "SHA256SUMS-macos-${ARCH}.txt")
ls -lh "$DMG_OUT"
cat "$DIST/SHA256SUMS-macos-${ARCH}.txt"
