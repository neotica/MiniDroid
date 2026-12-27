#!/usr/bin/env bash
set -euo pipefail

# Fetches a prebuilt NeoticaOS custom AOSP firmware release tarball from
# neotica-systems/NeoticaOS (GitHub Releases), verifies checksums and image
# integrity, and packs compressed assets into:
#   android-app/app/src/<flavor>/assets/images/
#
# Usage:
#   ./scripts/prepare-neotica-rom.sh neoticaDonut
#   ./scripts/prepare-neotica-rom.sh neoticaFroyo
#
# Environment variables (all optional):
#   NEOTICAOS_REPO     GitHub repo hosting firmware releases (default: neotica-systems/NeoticaOS)
#   NEOTICAOS_TAG      Release tag or "latest" (default: latest; resolves newest release for flavor)
#   NEOTICAOS_TARBALL  Optional path to a local firmware .tar.gz (skips GitHub download)
#   GITHUB_TOKEN       Optional GitHub token to avoid API rate limits

FLAVOR="${1:-neoticaDonut}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
IMG="$ROOT/images/$FLAVOR"
ASSETS="$ROOT/android-app/app/src/$FLAVOR/assets/images"
NEOTICAOS_REPO="${NEOTICAOS_REPO:-neotica-systems/NeoticaOS}"
NEOTICAOS_TAG="${NEOTICAOS_TAG:-latest}"

case "$FLAVOR" in
    neoticaDonut)
        ASSET_FILTER="1.6-donut-firmware"
        IMAGE_FORMAT="yaffs2"
        CHECK_ALIGNMENT=1
        ;;
    neoticaFroyo)
        ASSET_FILTER="2.2-froyo-firmware"
        IMAGE_FORMAT="yaffs2"
        CHECK_ALIGNMENT=1
        ;;
    *)
        echo "Unsupported NeoticaOS flavor: $FLAVOR (supported: neoticaDonut, neoticaFroyo)" >&2
        exit 1
        ;;
esac

mkdir -p "$IMG" "$ASSETS"

AUTH_HEADER=()
if [ -n "${GITHUB_TOKEN:-}" ]; then
    AUTH_HEADER=(-H "Authorization: Bearer $GITHUB_TOKEN")
fi

RESOLVED_TAG="local"
TARBALL_PATH=""

if [ -n "${NEOTICAOS_TARBALL:-}" ]; then
    if [ ! -f "$NEOTICAOS_TARBALL" ]; then
        echo "ERROR: NEOTICAOS_TARBALL not found: $NEOTICAOS_TARBALL" >&2
        exit 1
    fi
    TARBALL_PATH="$NEOTICAOS_TARBALL"
    echo "=== Using local NeoticaOS tarball: $TARBALL_PATH ==="
else
    echo "=== Resolving $FLAVOR firmware from $NEOTICAOS_REPO ($NEOTICAOS_TAG) ==="
    if [ "$NEOTICAOS_TAG" = "latest" ]; then
        API_URL="https://api.github.com/repos/$NEOTICAOS_REPO/releases?per_page=30"
    else
        API_URL="https://api.github.com/repos/$NEOTICAOS_REPO/releases/tags/$NEOTICAOS_TAG"
    fi

    if ! RELEASE_JSON="$(curl -fsSL "${AUTH_HEADER[@]}" -H "Accept: application/vnd.github+json" "$API_URL" 2>/dev/null)"; then
        if command -v gh >/dev/null 2>&1; then
            if [ "$NEOTICAOS_TAG" = "latest" ]; then
                RELEASE_JSON="$(gh api "repos/$NEOTICAOS_REPO/releases?per_page=30")"
            else
                RELEASE_JSON="$(gh api "repos/$NEOTICAOS_REPO/releases/tags/$NEOTICAOS_TAG")"
            fi
        else
            echo "ERROR: Failed to query $API_URL (set GITHUB_TOKEN or authenticate gh CLI)" >&2
            exit 1
        fi
    fi

    META_OUT="$(printf '%s' "$RELEASE_JSON" | python3 -c '
import json, sys
needle = sys.argv[1]
data = json.load(sys.stdin)
releases = data if isinstance(data, list) else [data]

def find_match(rels):
    for rel in rels:
        if rel.get("draft"):
            continue
        assets = rel.get("assets", [])
        tars = [a for a in assets if needle in a.get("name", "") and a.get("name", "").endswith(".tar.gz")]
        if tars:
            return rel, tars[0]
    return None, None

rel, tar = find_match([r for r in releases if not r.get("prerelease")])
if rel is None:
    rel, tar = find_match(releases)
if rel is None:
    tags = [r.get("tag_name", "") for r in releases[:10]]
    sys.stderr.write(f"ERROR: No firmware .tar.gz matching {needle!r} found in releases {tags}\n")
    sys.exit(1)

tag = rel.get("tag_name", "")
assets = rel.get("assets", [])
sums = [a for a in assets if a.get("name", "") == "SHA256SUMS.txt"]
sum_url = sums[0]["browser_download_url"] if sums else ""
print(tag)
print(tar["name"])
print(tar["browser_download_url"])
print(sum_url)
' "$ASSET_FILTER")"

    RESOLVED_TAG="$(printf '%s\n' "$META_OUT" | sed -n '1p')"
    TARBALL_NAME="$(printf '%s\n' "$META_OUT" | sed -n '2p')"
    TARBALL_URL="$(printf '%s\n' "$META_OUT" | sed -n '3p')"
    SUMS_URL="$(printf '%s\n' "$META_OUT" | sed -n '4p')"
    TARBALL_PATH="$IMG/$TARBALL_NAME"

    if [ ! -f "$TARBALL_PATH" ]; then
        echo "Downloading $TARBALL_NAME ($RESOLVED_TAG) from $TARBALL_URL ..."
        if ! curl -fSL -o "$TARBALL_PATH.tmp" "$TARBALL_URL"; then
            curl -fSL "${AUTH_HEADER[@]}" -o "$TARBALL_PATH.tmp" "$TARBALL_URL"
        fi
        mv "$TARBALL_PATH.tmp" "$TARBALL_PATH"
    else
        echo "Using cached $TARBALL_PATH ($RESOLVED_TAG)"
    fi

    if [ -n "$SUMS_URL" ]; then
        SUMS_FILE="$IMG/SHA256SUMS-${RESOLVED_TAG}.txt"
        if ! curl -fsSL -o "$SUMS_FILE" "$SUMS_URL"; then
            curl -fsSL "${AUTH_HEADER[@]}" -o "$SUMS_FILE" "$SUMS_URL"
        fi
        EXPECTED_LINE="$(grep -F "  $TARBALL_NAME" "$SUMS_FILE" || grep -F " $TARBALL_NAME" "$SUMS_FILE" || true)"
        if [ -n "$EXPECTED_LINE" ]; then
            echo "=== Verifying SHA-256 checksum for $TARBALL_NAME ==="
            EXPECTED_HASH="$(printf '%s' "$EXPECTED_LINE" | awk '{print $1}')"
            ACTUAL_HASH="$(sha256sum "$TARBALL_PATH" | awk '{print $1}')"
            if [ "$EXPECTED_HASH" != "$ACTUAL_HASH" ]; then
                echo "ERROR: SHA-256 mismatch for $TARBALL_NAME (expected $EXPECTED_HASH, got $ACTUAL_HASH)" >&2
                rm -f "$TARBALL_PATH"
                exit 1
            fi
            echo "Checksum OK ($ACTUAL_HASH)"
        fi
    fi
fi

# Extract firmware bundle into clean directory
EXTRACT_DIR="$IMG/extracted"
rm -rf "$EXTRACT_DIR"
mkdir -p "$EXTRACT_DIR"
tar -xzf "$TARBALL_PATH" --strip-components=1 -C "$EXTRACT_DIR"

for req in kernel-qemu ramdisk.img system.img userdata.img build.prop; do
    if [ ! -f "$EXTRACT_DIR/$req" ]; then
        echo "ERROR: Firmware bundle missing required file: $req" >&2
        exit 1
    fi
done

# Validate image format & branding
if [ "$IMAGE_FORMAT" = "yaffs2" ]; then
    for img_name in system.img userdata.img; do
        sz="$(wc -c < "$EXTRACT_DIR/$img_name" | tr -d ' ')"
        if [ "$sz" -le 0 ] || [ $((sz % 2112)) -ne 0 ]; then
            echo "ERROR: $img_name size ($sz bytes) is not a valid YAFFS2 image (multiple of 2112 bytes)" >&2
            exit 1
        fi
    done
fi

if [ "$CHECK_ALIGNMENT" -eq 1 ]; then
    if ! python3 -c 'import gzip, sys; sys.exit(0 if b"write /proc/cpu/alignment 2" in gzip.decompress(open(sys.argv[1], "rb").read()) else 1)' "$EXTRACT_DIR/ramdisk.img"; then
        echo "ERROR: ramdisk.img init.rc does not contain 'write /proc/cpu/alignment 2'" >&2
        exit 1
    fi
fi

grep -q '^ro.neotica.os=NeoticaOS$' "$EXTRACT_DIR/build.prop"
echo "=== Verified NeoticaOS firmware ($RESOLVED_TAG) ==="
grep -E '^(ro\.neotica\.|ro\.product\.(brand|manufacturer|model)=|ro\.build\.display\.id=)' "$EXTRACT_DIR/build.prop" || true

# Pack assets for MiniDroid APK
echo "=== Packing $FLAVOR assets into $ASSETS ==="
rm -rf "$ASSETS"
mkdir -p "$ASSETS"
cp "$EXTRACT_DIR/kernel-qemu" "$ASSETS/kernel-qemu"
cp "$EXTRACT_DIR/ramdisk.img" "$ASSETS/ramdisk.img"
gzip -6 -c "$EXTRACT_DIR/system.img" > "$ASSETS/system.img.z"
gzip -6 -c "$EXTRACT_DIR/userdata.img" > "$ASSETS/userdata.img.z"

# Write content fingerprint so ImageInstaller automatically refreshes system/ramdisk/kernel
# on APK upgrade whenever a newer NeoticaOS release is bundled (preserving userdata/sdcard).
python3 - "$ASSETS" "$RESOLVED_TAG" <<'PY'
import hashlib, os, sys
assets_dir, tag = sys.argv[1], sys.argv[2]
h = hashlib.sha256()
for name in ("kernel-qemu", "ramdisk.img", "system.img.z"):
    with open(os.path.join(assets_dir, name), "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
fp = f"{tag}:{h.hexdigest()[:16]}"
with open(os.path.join(assets_dir, "rom.fingerprint"), "w", encoding="utf-8") as f:
    f.write(fp + "\n")
print(f"Wrote rom.fingerprint: {fp}")
PY

cat > "$IMG/release.env" <<EOF
NEOTICAOS_REPO=${NEOTICAOS_REPO}
NEOTICAOS_TAG=${RESOLVED_TAG}
NEOTICAOS_TARBALL=$(basename "$TARBALL_PATH")
EOF

ls -lh "$ASSETS"
