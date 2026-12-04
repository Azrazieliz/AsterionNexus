#!/usr/bin/env bash
set -euo pipefail

output=${1:?AAR output directory required}
repo=$(cd "$(dirname "$0")/.." && pwd)
source_dir="$repo/vendor/asterion-format"
expected=$(git -C "$repo" rev-parse HEAD:vendor/asterion-format)
if [[ ! -f "$source_dir/native/android/build.sh" ]]; then
    git -C "$repo" submodule update --init --depth 1 vendor/asterion-format
fi
test "$(git -C "$source_dir" rev-parse HEAD)" = "$expected"
git -C "$source_dir" diff --quiet "$expected" -- native

sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [[ -z "$sdk" && -f "$repo/local.properties" ]]; then
    sdk=$(sed -n 's/^sdk\.dir=//p' "$repo/local.properties" | head -n 1)
fi
test -n "$sdk" || { echo 'Set ANDROID_HOME to build the shared Asterion runtime'; exit 2; }
export ANDROID_NDK_HOME=${NEXUS_ANDROID_NDK_HOME:-"$sdk/ndk/26.3.11579264"}
export ANDROID_JAR="$sdk/platforms/android-36/android.jar"
if [[ ! -d "$ANDROID_NDK_HOME/toolchains/llvm" ]]; then
    "$sdk/cmdline-tools/latest/bin/sdkmanager" "ndk;26.3.11579264"
fi
test -f "$ANDROID_JAR"
case "$(uname -s)" in
    Darwin*) export ANDROID_NDK_HOST=darwin-x86_64 ;;
    MINGW*|MSYS*) export ANDROID_NDK_HOST=windows-x86_64 ;;
esac
rustup target add aarch64-linux-android x86_64-linux-android
mkdir -p "$output"
export CARGO_TARGET_DIR="$(cd "$output" && pwd)/cargo"
bash "$source_dir/native/android/build.sh" "$output" arm64-v8a x86_64
