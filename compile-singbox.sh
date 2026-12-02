#!/bin/bash
set -o errexit
set -o pipefail
set -o nounset
__dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# Builds the sing-box core the app runs for a TUIC profile. Xray-core has no TUIC
# outbound, so a TUIC profile's traffic goes through sing-box instead: sing-box dials the
# TUIC server over QUIC and serves a SOCKS inbound on the loopback, which the profile's
# Xray outbound dials, see TuicCoreManager.
#
# The binary is a static GOOS=linux build, the way the Psiphon client is built in
# compile-psiphon.sh: a GOOS=android build needs cgo and the NDK, while a
# CGO_ENABLED=0 linux ELF runs as it is on Android. It is staged as libsing-box.so
# beside libaether.so, so that the installer extracts it next to the core with execute
# permission. The version is pinned; bump it deliberately, after checking the sing-box
# changelog, because a new major may change the configuration format TuicCore writes.
#
# sing-box is Apache-2.0, github.com/sagernet/sing-box.

SINGBOX_VERSION="v1.14.7"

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

OUT_DIR="$__dir/libs-singbox"
mkdir -p "$OUT_DIR"

for abi in $ABIS; do
  goarch="$(goarch_for "$abi")"
  goarm="$(goarm_for "$abi")"
  stage="$(mktemp -d)"

  echo "[sing-box] building sing-box $SINGBOX_VERSION for $abi (linux/$goarch${goarm:+ v$goarm})"
  # Build from a checkout of the pinned tag: the repo's own go.mod/go.sum are
  # complete, so no throwaway-module resolution is needed. (go install refuses
  # cross-compiled binaries when GOBIN is set, and a throwaway module cannot
  # keep the cmd requirement through go mod tidy, because it has no source
  # files of its own importing it.)
  git clone --depth 1 --branch "$SINGBOX_VERSION" https://github.com/sagernet/sing-box.git "$stage/src" >/dev/null
  (cd "$stage/src" && \
    GOOS=linux GOARCH="$goarch" GOARM="$goarm" CGO_ENABLED=0 \
      go build -o "$stage/sing-box" ./cmd/sing-box)

  produced="$stage/sing-box"
  if [[ ! -f "$produced" ]]; then
    echo "sing-box binary missing for $abi: $produced"
    exit 1
  fi

  mkdir -p "$OUT_DIR/$abi"
  cp "$produced" "$OUT_DIR/$abi/libsing-box.so"
  rm -rf "$stage"
done

echo "[sing-box] staged:"
for abi in $ABIS; do
  ls -la "$OUT_DIR/$abi/libsing-box.so"
done
