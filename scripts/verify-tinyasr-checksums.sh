#!/usr/bin/env bash
# Verifies prebuilt libtinyasr_jni.so files against tinyasr/jniLibs.sha256.
set -eu

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root/tinyasr"

fail=0
sha256sum -c jniLibs.sha256 || fail=1

# Any .so on disk that is not listed is also a failure.
while IFS= read -r f; do
  if ! grep -qF -- "  $f" jniLibs.sha256; then
    echo "Not listed in jniLibs.sha256: $f"
    fail=1
  fi
done < <(find src/main/jniLibs -type f -name '*.so' | LC_ALL=C sort)

if [ "$fail" -ne 0 ]; then
  cat >&2 <<'M'
ERROR: the prebuilt libtinyasr_jni.so files no longer match tinyasr/jniLibs.sha256.
If the change is intentional, run scripts/build-tinyasr.sh and update
tinyasr/TINYASR_PROVENANCE.md.
Otherwise the binaries were modified unexpectedly: investigate.
M
  exit 1
fi
echo "tinyasr native library checksums OK"
