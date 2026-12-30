#!/usr/bin/env bash
# Builds prebuilt libtinyasr_jni.so for Android (arm64-v8a, x86_64) from the pinned
# dkaraush/tinyasr commit and updates tinyasr/jniLibs.sha256.
#
# Requirements:
#   - Rust toolchain with targets aarch64-linux-android and x86_64-linux-android
#   - Android NDK (ANDROID_NDK_HOME, or newest under $ANDROID_HOME/ndk/)
#
# Usage:
#   bash scripts/build-tinyasr.sh [--source /path/to/tinyasr]
set -euo pipefail

TINYASR_REPO="https://github.com/dkaraush/tinyasr.git"
TINYASR_COMMIT="c2e03f26442ab2e4b9e14c3919a85eede2f86d84"
ANDROID_API=26

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
src_dir=""
while [ $# -gt 0 ]; do
  case "$1" in
    --source) src_dir="$2"; shift 2 ;;
    *) echo "Unknown arg: $1" >&2; exit 2 ;;
  esac
done

ndk="${ANDROID_NDK_HOME:-}"
if [ -z "$ndk" ] && [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME/ndk" ]; then
  ndk="$(ls -d "$ANDROID_HOME/ndk/"* | sort -V | tail -n 1)"
fi
if [ -z "$ndk" ] || [ ! -d "$ndk" ]; then
  echo "ERROR: Set ANDROID_NDK_HOME or install an NDK under \$ANDROID_HOME/ndk/" >&2
  exit 1
fi

host_tag="linux-x86_64"
case "$(uname -s)-$(uname -m)" in
  Darwin-arm64|Darwin-x86_64) host_tag="darwin-x86_64" ;;
  Linux-x86_64) host_tag="linux-x86_64" ;;
esac
toolchain="$ndk/toolchains/llvm/prebuilt/$host_tag/bin"
if [ ! -d "$toolchain" ]; then
  echo "ERROR: NDK toolchain not found at $toolchain" >&2
  exit 1
fi

tmp_clone=""
if [ -z "$src_dir" ]; then
  tmp_clone="$(mktemp -d)"
  trap 'rm -rf "$tmp_clone"' EXIT
  git clone --filter=blob:none --no-checkout "$TINYASR_REPO" "$tmp_clone"
  git -C "$tmp_clone" sparse-checkout set Cargo.toml src include LICENSE README.md
  git -C "$tmp_clone" checkout "$TINYASR_COMMIT"
  src_dir="$tmp_clone"
fi

jni_c="$root/tinyasr/src/main/c/tinyasr_jni.c"
out_base="$root/tinyasr/src/main/jniLibs"

build_abi() {
  local abi="$1"
  local rust_target="$2"
  local clang_prefix="$3"
  local cc="$toolchain/${clang_prefix}${ANDROID_API}-clang"
  local strip_bin="$toolchain/llvm-strip"

  echo "==> Building tinyasr ($abi / $rust_target)..."
  (
    cd "$src_dir"
    cargo build --release --features c-api --target "$rust_target"
  )

  local static_lib="$src_dir/target/$rust_target/release/libtinyasr.a"
  local out_dir="$out_base/$abi"
  mkdir -p "$out_dir"
  local out_so="$out_dir/libtinyasr_jni.so"

  "$cc" -shared -O2 -fPIC \
    -I"$src_dir/include" \
    -Wl,-z,max-page-size=16384 \
    -Wl,--gc-sections \
    -Wl,--exclude-libs,ALL \
    "$jni_c" "$static_lib" \
    -lm -ldl -llog \
    -o "$out_so"

  "$strip_bin" --strip-unneeded "$out_so"
  ls -lh "$out_so"
}

build_abi "arm64-v8a" "aarch64-linux-android" "aarch64-linux-android"
build_abi "x86_64" "x86_64-linux-android" "x86_64-linux-android"

(
  cd "$root/tinyasr"
  find src/main/jniLibs -type f -name '*.so' | LC_ALL=C sort | xargs sha256sum > jniLibs.sha256
)
cat "$root/tinyasr/jniLibs.sha256"
echo "Done."
