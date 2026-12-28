#!/usr/bin/env bash
set -euo pipefail

# Builds a self-contained Goldfish-only QEMU 11.1.3 (arm-softmmu) binary for macOS
# with all non-system Homebrew dylibs bundled into Frameworks/ and rewritten to
# @executable_path/../Frameworks/ so MiniDroid.app needs zero Homebrew dependencies.

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ARCH="$(uname -m)"
BUILD_ROOT="$ROOT/build-macos"
SRC="$BUILD_ROOT/qemu-11.1.3"
OUT="$BUILD_ROOT/build-$ARCH"
DIST="$BUILD_ROOT/out/$ARCH"

if [ "$(uname -s)" != "Darwin" ]; then
    echo "ERROR: scripts/build-macos-qemu.sh must be run on macOS." >&2
    exit 1
fi

if [ -d /opt/homebrew/bin ]; then
    export PATH="/opt/homebrew/bin:$PATH"
fi

mkdir -p "$BUILD_ROOT" "$DIST/MacOS" "$DIST/Frameworks" "$DIST/share/qemu/keymaps"

# 0. Fetch QEMU 11.1.3 tarball if missing
if [ ! -f "$ROOT/qemu-11.1.3.tar.xz" ]; then
    echo "=== Downloading QEMU 11.1.3 tarball ==="
    curl -fSL -o "$ROOT/qemu-11.1.3.tar.xz.tmp" "https://download.qemu.org/qemu-11.1.3.tar.xz"
    mv "$ROOT/qemu-11.1.3.tar.xz.tmp" "$ROOT/qemu-11.1.3.tar.xz"
fi

# 1. Extract & apply Goldfish patches
if [ ! -d "$SRC" ]; then
    echo "=== Extracting QEMU 11.1.3 for macOS ($ARCH) ==="
    tar -xf "$ROOT/qemu-11.1.3.tar.xz" -C "$BUILD_ROOT"
    "$ROOT/scripts/apply-goldfish.sh" "$SRC"

    # Strip unrelated ARM boards so build is fast and binary stays compact (~12-15 MB)
    cat > "$SRC/configs/devices/arm-softmmu/default.mak" << 'EOF'
CONFIG_I2C_DEVICES=n
CONFIG_PCI_DEVICES=n
CONFIG_TEST_DEVICES=n
CONFIG_ARM_VIRT=n
CONFIG_CUBIEBOARD=n
CONFIG_EXYNOS4=n
CONFIG_INTEGRATOR=n
CONFIG_FSL_IMX31=n
CONFIG_MUSICPAL=n
CONFIG_MPS3R=n
CONFIG_MUSCA=n
CONFIG_SX1=n
CONFIG_STELLARIS=n
CONFIG_STM32VLDISCOVERY=n
CONFIG_B_L475E_IOT01A=n
CONFIG_REALVIEW=n
CONFIG_VERSATILE=n
CONFIG_VEXPRESS=n
CONFIG_ZYNQ=n
CONFIG_NPCM7XX=n
CONFIG_COLLIE=n
CONFIG_ASPEED_SOC=n
CONFIG_NETDUINO2=n
CONFIG_NETDUINOPLUS2=n
CONFIG_OLIMEX_STM32_H405=n
CONFIG_MPS2=n
CONFIG_RASPI=n
CONFIG_DIGIC=n
CONFIG_SABRELITE=n
CONFIG_EMCRAFT_SF2=n
CONFIG_MICROBIT=n
CONFIG_FSL_IMX25=n
CONFIG_FSL_IMX7=n
CONFIG_FSL_IMX6UL=n
CONFIG_ALLWINNER_H3=n
CONFIG_ALLWINNER_R40=n
CONFIG_MAX78000_SOC=n
CONFIG_MAX78000FTHR=n
CONFIG_FSL_IMX8MP_EVK=n
CONFIG_FSL_IMX8MM_EVK=n
CONFIG_NPCM8XX=n
CONFIG_XLNX_ZYNQMP_ARM=n
CONFIG_XLNX_VERSAL=n
CONFIG_SBSA_REF=n
CONFIG_ARM_GICV5=y
CONFIG_ANDROID_GOLDFISH=y
EOF
else
    cp "$ROOT"/goldfish/hw/arm/goldfish/* "$SRC/hw/arm/goldfish/"
fi

# 2. Configure & build headless VNC + SLiRP + Goldfish QEMU
if [ ! -f "$OUT/build.ninja" ]; then
    echo "=== Configuring QEMU 11.1.3 for macOS ($ARCH) ==="
    rm -rf "$OUT"
    mkdir -p "$OUT"
    (
        cd "$OUT"
        BREW_PREFIX="$(brew --prefix 2>/dev/null || echo /opt/homebrew)"
        "$SRC/configure" \
            --target-list=arm-softmmu \
            --without-default-features \
            --extra-cflags="-I${BREW_PREFIX}/include" \
            --extra-ldflags="-L${BREW_PREFIX}/lib" \
            --enable-tcg \
            --enable-pixman \
            --enable-vnc \
            --enable-slirp \
            --enable-fdt=system \
            --enable-trace-backends=nop \
            --audio-drv-list= \
            --disable-cocoa \
            --disable-tools \
            --disable-docs \
            --disable-guest-agent \
            --disable-werror \
            --disable-qom-cast-debug \
            --disable-debug-info
    )
fi

echo "=== Building qemu-system-arm ($ARCH) ==="
ninja -C "$OUT" -j"$(sysctl -n hw.ncpu)" qemu-system-arm

cp "$OUT/qemu-system-arm" "$DIST/MacOS/qemu-system-arm"
chmod 755 "$DIST/MacOS/qemu-system-arm"
strip -x "$DIST/MacOS/qemu-system-arm" || true

# Copy keymaps so -L finds en-us cleanly
cp -f "$SRC/pc-bios/keymaps/en-us" "$SRC/pc-bios/keymaps/common" "$SRC/pc-bios/keymaps/modifiers" "$DIST/share/qemu/keymaps/" 2>/dev/null || true

# 3. Recursively bundle non-system dylibs & rewrite install names
echo "=== Bundling non-system dylibs into $DIST/Frameworks ==="
python3 - "$DIST/MacOS/qemu-system-arm" "$DIST/Frameworks" <<'PY'
import os, shutil, subprocess, sys
from collections import deque

main_bin = os.path.abspath(sys.argv[1])
fw_dir = os.path.abspath(sys.argv[2])
os.makedirs(fw_dir, exist_ok=True)

def get_deps(path):
    out = subprocess.check_output(["otool", "-L", path], text=True)
    deps = []
    for line in out.splitlines()[1:]:
        line = line.strip()
        if not line:
            continue
        dep = line.split(" (", 1)[0].strip()
        if dep == path:
            continue
        deps.append(dep)
    return deps

def is_system(dep):
    return dep.startswith("/usr/lib/") or dep.startswith("/System/Library/")

def resolve_dep(dep, parent_real):
    if os.path.isabs(dep) and os.path.exists(dep):
        return os.path.realpath(dep)
    if dep.startswith("@loader_path/"):
        cand = os.path.join(os.path.dirname(parent_real), dep[len("@loader_path/"):])
        if os.path.exists(cand):
            return os.path.realpath(cand)
    if dep.startswith("@rpath/"):
        name = dep[len("@rpath/"):]
        for base in ("/opt/homebrew/lib", "/usr/local/lib", os.path.dirname(parent_real)):
            cand = os.path.join(base, name)
            if os.path.exists(cand):
                return os.path.realpath(cand)
    raise RuntimeError(f"Cannot resolve dylib dependency {dep!r} referenced by {parent_real}")

copied = {}  # basename -> original realpath
queue = deque([(main_bin, main_bin, True)])
processed = set()

while queue:
    target_path, orig_real, is_main = queue.popleft()
    if target_path in processed:
        continue
    processed.add(target_path)

    for dep in get_deps(target_path):
        if is_system(dep) or dep.startswith("@executable_path/"):
            continue
        if not is_main and dep.startswith("@loader_path/") and os.path.exists(os.path.join(fw_dir, os.path.basename(dep))):
            continue
        resolved = resolve_dep(dep, orig_real)
        base = os.path.basename(resolved)
        dst = os.path.join(fw_dir, base)
        if base not in copied:
            shutil.copy2(resolved, dst)
            os.chmod(dst, 0o755)
            subprocess.check_call(["install_name_tool", "-id", f"@loader_path/{base}", dst])
            copied[base] = resolved
            queue.append((dst, resolved, False))
        new_ref = f"@executable_path/../Frameworks/{base}" if is_main else f"@loader_path/{base}"
        if dep != new_ref:
            subprocess.check_call(["install_name_tool", "-change", dep, new_ref, target_path])

# Ad-hoc sign all bundled dylibs and qemu-system-arm (required on Apple Silicon)
for base in sorted(copied.keys()):
    dst = os.path.join(fw_dir, base)
    subprocess.check_call(["codesign", "--force", "--sign", "-", dst])
subprocess.check_call(["codesign", "--force", "--sign", "-", main_bin])

# Final verification: zero Homebrew/local absolute paths allowed
for check_path in [main_bin] + [os.path.join(fw_dir, b) for b in sorted(copied.keys())]:
    for dep in get_deps(check_path):
        if dep.startswith("/opt/homebrew") or dep.startswith("/usr/local"):
            raise RuntimeError(f"Unbundled Homebrew dependency {dep} remains in {check_path}")

print(f"Bundled {len(copied)} dylibs cleanly: {sorted(copied.keys())}")
PY

echo "=== macOS Goldfish QEMU ready ==="
ls -lh "$DIST/MacOS/qemu-system-arm"
otool -L "$DIST/MacOS/qemu-system-arm"
"$DIST/MacOS/qemu-system-arm" -M help | grep -i goldfish
