#!/bin/bash
set -o errexit
set -o pipefail
set -o nounset
__dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# Builds the Mihomo core (Clash Meta, MetaCubeX/mihomo) the app runs for a Clash
# profile. Xray-core has no Clash support, so a Clash profile's traffic goes through
# Mihomo instead: Mihomo reads the profile's Clash YAML configuration and serves a
# SOCKS inbound on the loopback, which the profile's Xray outbound dials, see
# MihomoCoreManager. The same pattern as the TUIC core, see compile-singbox.sh.
#
# The binary is a static GOOS=linux build, the way the Psiphon client is built in
# compile-psiphon.sh: a GOOS=android build needs cgo and the NDK, while a
# CGO_ENABLED=0 linux ELF runs as it is on Android. It is staged as libmihomo.so
# beside libsing-box.so, so that the installer extracts it next to the core with
# execute permission. The version is pinned; bump it deliberately, after checking the
# Mihomo changelog, because a new major may change the configuration format
# MihomoCore writes. No build tag is used: with_gvisor (TUN) is not needed, Xray
# owns the tunnel, and the Clash YAML of a profile must not enable tun.
#
# Mihomo is GPL-3.0, github.com/MetaCubeX/mihomo. Downstream projects not
# affiliated with MetaCubeX must not contain the word "mihomo" in their names;
# SaeidNG does not, so this is fine.
#
# SaeidNG: Mihomo core + Clash support, see MihomoCoreManager.

MIHOMO_VERSION="v1.19.34"

if ! command -v go >/dev/null 2>&1; then
  echo "Go: go not found. install the Go toolchain"
  exit 1
fi

# The same ABIs the core is built for; see compile-aether.sh.
ABIS="armeabi-v7a arm64-v8a x86_64"

goarch_for () {
  case "$1" in
    armeabi-v7a) echo "arm" ;;
    arm64-v8a)   echo "arm64" ;;
    x86_64)      echo "amd64" ;;
    *) echo "unsupported abi: $1" >&2; exit 1 ;;
  esac
}

goarm_for () {
  case "$1" in
    armeabi-v7a) echo "7" ;;
    *)           echo "" ;;
  esac
}

OUT_DIR="$__dir/libs-mihomo"
mkdir -p "$OUT_DIR"

for abi in $ABIS; do
  goarch="$(goarch_for "$abi")"
  goarm="$(goarm_for "$abi")"
  stage="$(mktemp -d)"

  echo "[mihomo] building mihomo $MIHOMO_VERSION for $abi (linux/$goarch${goarm:+ v$goarm})"
  # Build from a checkout of the pinned tag: the repo's own go.mod/go.sum are
  # complete, so no throwaway-module resolution is needed. The main package is at
  # the repository root.
  git clone --depth 1 --branch "$MIHOMO_VERSION" https://github.com/MetaCubeX/mihomo.git "$stage/src" >/dev/null
  (cd "$stage/src" && \
    GOOS=linux GOARCH="$goarch" GOARM="$goarm" CGO_ENABLED=0 \
      go build -trimpath -o "$stage/mihomo" .)

  produced="$stage/mihomo"
  if [[ ! -f "$produced" ]]; then
    echo "mihomo binary missing for $abi: $produced"
    exit 1
  fi

  mkdir -p "$OUT_DIR/$abi"
  cp "$produced" "$OUT_DIR/$abi/libmihomo.so"
  rm -rf "$stage"
done

echo "[mihomo] staged:"
for abi in $ABIS; do
  ls -la "$OUT_DIR/$abi/libmihomo.so"
done
