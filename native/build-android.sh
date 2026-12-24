#!/usr/bin/env bash
set -euo pipefail
ndk=${ANDROID_NDK_HOME:-"$ANDROID_SDK_ROOT/ndk/$NDK_VERSION"}
case "$(uname -s)" in
    Darwin) host=darwin-x86_64 ;;
    Linux) host=linux-x86_64 ;;
    *) echo "Run on Linux or macOS" >&2; exit 1 ;;
esac
bin="$ndk/toolchains/llvm/prebuilt/$host/bin"
export PATH="$ANDROID_SDK_ROOT/cmake/3.22.1/bin:$bin:$PATH"
export CC_aarch64_linux_android="$bin/aarch64-linux-android26-clang"
export CXX_aarch64_linux_android="$bin/aarch64-linux-android26-clang++"
export AR_aarch64_linux_android="$bin/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_aarch64_linux_android"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
export ANDROID_NDK_HOME="$ndk"
export CMAKE_TOOLCHAIN_FILE_aarch64_linux_android="$PWD/opus-android.cmake"
export CMAKE_GENERATOR_aarch64_linux_android=Ninja
export OPUS_NO_PKG=1
cargo build --locked --release --target aarch64-linux-android
mkdir -p "$1/arm64-v8a"
cp "${CARGO_TARGET_DIR:-target}/aarch64-linux-android/release/libteamvoice.so" "$1/arm64-v8a/"
