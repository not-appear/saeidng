#!/bin/bash
set -o errexit
set -o pipefail
set -o nounset
__dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# Builds the sing-box core the app runs for a TUIC profile. Xray-core has no TUIC
# outbound, so a TUIC profile's traffic goes through sing-box instead: sing-box dials the
# TUIC server over QUIC and serves a SOCKS inbound on the loopback, which the profile's
# Xray outbound dials, see TuicCoreManager. The same core also carries the AnyTLS
# profiles (AnyTlsCoreManager, on port 10830) and, once it has AmneziaWG, the
# AmneziaWG profiles (AmneziaWgCoreManager, on port 10831).
#
# SaeidNG: AmneziaWG is NOT in this build. Upstream sing-box has no AmneziaWG; it
# needs the `with_awg` build tag, available only in the sing-box-lx fork
# (helloworld1479/sing-box-lx), whose releases are based on sing-box
# v1.14.0-alpha/beta, NOT the stable v1.14.7 pinned here. Switching the core to that
# fork now would downgrade the core under the TUIC path, whose first real test is
# still pending, so the switch was deliberately NOT made. To enable AmneziaWG later:
# clone the fork with --recurse-submodules (with_awg lives in the
# Leadaxe/wireguard-go submodule), build it with `make -f Makefile.lx lx-build`,
# validate the configuration AmneziaWgCore writes with `sing-box check -c`, and flip
# AmneziaWgCoreManager.SUPPORTED to true. Do not bump SINGBOX_VERSION to an
# alpha/beta for this; the fork is a separate source from the pinned stable release.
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
