#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${NEXORA_RUNTIME_WORK:-$ROOT/.nexora-runtime-build}"
BUILDROOT_VERSION="2026.08"
BUILDROOT_URL="https://gitlab.com/buildroot.org/buildroot.git"
JOBS="${BUILD_JOBS:-2}"
SOURCE="$WORK/buildroot"
OUTPUT="$WORK/output"
STAGE="$ROOT/artifacts/nexora-runtime-aarch64"

command -v git >/dev/null || { echo "git is required" >&2; exit 1; }
command -v make >/dev/null || { echo "make is required" >&2; exit 1; }
command -v gcc >/dev/null || { echo "a host C compiler is required" >&2; exit 1; }
command -v python3 >/dev/null || { echo "python3 is required" >&2; exit 1; }

mkdir -p "$WORK"
if [[ ! -d "$SOURCE/.git" ]]; then
  git clone --depth 1 --branch "$BUILDROOT_VERSION" "$BUILDROOT_URL" "$SOURCE"
else
  git -C "$SOURCE" fetch --depth 1 origin "refs/tags/$BUILDROOT_VERSION:refs/tags/$BUILDROOT_VERSION"
  git -C "$SOURCE" checkout --detach "$BUILDROOT_VERSION"
fi

mkdir -p "$OUTPUT"
cp "$ROOT/nexora-runtime/buildroot.config" "$OUTPUT/.config"
make -C "$SOURCE" O="$OUTPUT" olddefconfig
python3 "$ROOT/scripts/validate-nexora-config.py" "$OUTPUT/.config"
make -C "$SOURCE" O="$OUTPUT" -j"$JOBS"

ROOTFS="$OUTPUT/images/rootfs.tar"
test -s "$ROOTFS" || { echo "Buildroot did not produce rootfs.tar" >&2; exit 1; }

rm -rf "$STAGE"
mkdir -p "$STAGE"
install -m 0644 "$ROOTFS" "$STAGE/rootfs.tar"
python3 "$ROOT/scripts/generate-nexora-package-catalog.py" "$SOURCE" "$STAGE/source-catalog.json"
cp "$ROOT/nexora-runtime/packages.lock" "$STAGE/packages.lock"
{
  echo "NEXORA Runtime AArch64"
  echo "Buildroot: $BUILDROOT_VERSION"
  echo "Buildroot commit: $(git -C "$SOURCE" rev-parse HEAD)"
  echo "Userspace ABI: Linux AArch64 / musl"
  echo "Root filesystem: NEXORA-built; no distribution image imported"
  echo "Build timestamp: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
} > "$STAGE/BUILD_INFO.txt"
(
  cd "$STAGE"
  sha256sum rootfs.tar packages.lock source-catalog.json BUILD_INFO.txt > SHA256SUMS
)
echo "NEXORA Runtime staged at $STAGE"
