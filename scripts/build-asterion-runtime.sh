#!/usr/bin/env bash
# Build the exact SDK embedded in Nexus, not a separately installed application.
set -euo pipefail
out=${1:?output directory}
root=$(cd "$(dirname "$0")/.." && pwd)
source_dir="$root/vendor/asterion-format"
pin=$(git -C "$root" ls-tree HEAD vendor/asterion-format | awk '{print $3}')
test -n "$pin"
if [[ ! -f "$source_dir/native/android/build.sh" ]]; then
    git -C "$root" submodule update --init --depth 1 vendor/asterion-format
fi
test "$(git -C "$source_dir" rev-parse HEAD)" = "$pin"
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
export ANDROID_NDK_HOME=${ANDROID_NDK_HOME:-"$sdk/ndk/26.3.11579264"}
export ANDROID_JAR=${ANDROID_JAR:-"$sdk/platforms/android-36/android.jar"}
case "$(uname -s)" in Darwin*) export ANDROID_NDK_HOST=darwin-x86_64;; MINGW*|MSYS*) export ANDROID_NDK_HOST=windows-x86_64;; esac
for target in aarch64-linux-android x86_64-linux-android; do
    if ! rustup target list --installed | grep -Fxq "$target"; then rustup target add "$target"; fi
done
bash "$source_dir/native/android/build.sh" "$out" arm64-v8a x86_64
