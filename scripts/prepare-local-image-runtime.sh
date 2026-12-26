#!/usr/bin/env bash
set -euo pipefail

archive=$1
sdk=$2
source=$3
output=$4
emulator=$5
ndk_version=28.2.13676358
toolchain="$sdk/ndk/$ndk_version/toolchains/llvm/prebuilt/linux-x86_64/bin"
expected_sha=798d425d570e70a2d505e64e22658cd7791cbc449259e2b40b15c0268faf03b7

if [[ ! -f "$archive" ]]; then
    echo "Provide the official LiteRT-LM C API 1.2.0 archive using AUVLO_LITERT_C_ARCHIVE." >&2
    exit 1
fi
if [[ ! -x "$toolchain/aarch64-linux-android33-clang++" ]]; then
    echo "Install Android NDK $ndk_version in the Android SDK before building Dev." >&2
    exit 1
fi

printf '%s  %s\n' "$expected_sha" "$archive" | sha256sum --check
mkdir -p "$(dirname -- "$output")"
scratch=$(mktemp -d "$output.tmp.XXXXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
unzip -q "$archive" 'include/*' 'licenses/*' LICENSE -d "$scratch"
mkdir -p "$output/assets/local-image-litert"
cp -R "$scratch/licenses" "$scratch/LICENSE" "$output/assets/local-image-litert/"

compile_abi() {
    local platform=$1 abi=$2 target=$3
    local destination="$output/jni/$abi"
    mkdir -p "$destination"
    unzip -p "$archive" "lib/$platform/liblitert-lm.so" > "$destination/liblitert-lm.so"
    "$toolchain/${target}33-clang++" -std=c++17 -O2 -fPIC -fvisibility=hidden -shared \
        -static-libstdc++ -Wl,--no-undefined -Wl,-soname,libauvlo_local_image.so \
        -I "$scratch/include" "$source" "$destination/liblitert-lm.so" \
        -o "$destination/libauvlo_local_image.so"
}

compile_abi android_arm64 arm64-v8a aarch64-linux-android
if [[ "$emulator" == true ]]; then
    compile_abi android_x86_64 x86_64 x86_64-linux-android
fi
