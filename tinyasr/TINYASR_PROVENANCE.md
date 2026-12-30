# libtinyasr_jni.so provenance

Source repo: https://github.com/dkaraush/tinyasr
License: Apache-2.0

Built from tinyasr commit: c2e03f26442ab2e4b9e14c3919a85eede2f86d84

Built with `scripts/build-tinyasr.sh` using Rust `cargo build --release --features c-api`
linked with `tinyasr/src/main/c/tinyasr_jni.c` via Android NDK 29 (API 26, 16KB ELF page alignment).

Binaries (`src/main/jniLibs/`): `arm64-v8a/libtinyasr_jni.so`, `x86_64/libtinyasr_jni.so`.
Checksums: `jniLibs.sha256`.

## How to update

1. Update `TINYASR_COMMIT` in `scripts/build-tinyasr.sh`.
2. Run `bash scripts/build-tinyasr.sh`.
3. Update `Built from tinyasr commit:` above.
4. Commit the `.so` files, `jniLibs.sha256`, `scripts/build-tinyasr.sh`, and this file together.

## How to verify

```
bash scripts/verify-tinyasr-checksums.sh
```

This runs `sha256sum -c` in `tinyasr/` and fails on any mismatch or unlisted `.so`.
It runs in CI (PR checks and release).
