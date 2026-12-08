#!/bin/bash
#
# Cross-compile foo2hbpl1 as a position-independent executable for each
# Android ABI. Android only lets apps execute files from their native
# library directory, so the executable is named lib<name>.so and shipped
# as a jniLib (extracted to disk via useLegacyPackaging).
#
#   native/build-native.sh <ndk-dir> <out-jniLibs-dir> <minSdk>
#
set -euo pipefail

NDK=${1:?ndk dir}
OUT=${2:?output dir}
API=${3:?min sdk}
SRC=$(cd "$(dirname "$0")" && pwd)/foo2hbpl1.c
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin

declare -A TARGET=(
    [arm64-v8a]=aarch64-linux-android
    [armeabi-v7a]=armv7a-linux-androideabi
    [x86_64]=x86_64-linux-android
)

for abi in "${!TARGET[@]}"; do
    mkdir -p "$OUT/$abi"
    "$TC/clang" --target="${TARGET[$abi]}$API" \
	-std=gnu17 -O2 -Wall -fPIE -pie \
	-Wl,-z,max-page-size=16384 -Wl,--build-id=none -s \
	-o "$OUT/$abi/libfoo2hbpl1.so" "$SRC"
done
