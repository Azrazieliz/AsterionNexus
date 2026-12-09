#!/usr/bin/env bash
set -euo pipefail

output=${1:?AAR output directory required}
repo=$(cd "$(dirname "$0")/.." && pwd)
source_dir="$repo/vendor/asterion-format"
expected=$(git -C "$repo" rev-parse HEAD:vendor/asterion-format)
# Do not overwrite a developer's uncommitted dependency changes.
if [[ -f "$source_dir/.git" || -d "$source_dir/.git" ]]; then
    test -z "$(git -C "$source_dir" status --porcelain --untracked-files=normal)" || {
        echo 'Asterion dependency has local changes; preserve them before building' >&2
        exit 2
    }
fi
if [[ ! -f "$source_dir/native/android/build.sh" ]] || [[ "$(git -C "$source_dir" rev-parse HEAD 2>/dev/null || true)" != "$expected" ]]; then
    git -C "$repo" submodule update --init --checkout vendor/asterion-format
fi
test "$(git -C "$source_dir" rev-parse HEAD)" = "$expected"
git -C "$source_dir" diff --quiet "$expected" -- native
# The Checkpoint 19 shared build uses the licensed generic QNN runtime and
# exact device-selected HTP skeletons. Do not fetch an arbitrary SDK or
# pretend an unqualified CPU fallback is the required phone backend.
if grep -q 'QNN_SDK_ROOT' "$source_dir/native/android/build.sh"; then
    : "${QNN_SDK_ROOT:?Set QNN_SDK_ROOT to the licensed installed QAIRT SDK}"
    test -d "$QNN_SDK_ROOT/include/QNN"
    if grep -q 'package_qairt.py' "$source_dir/native/android/build.sh"; then
        # The integrated runtime owns exact QAIRT selection and its ELF/
        # asset receipt. No host bypass, old skeleton override, or automatic
        # acceptance of the local SDK packaging license.
        test -f "$source_dir/native/android/package_qairt.py"
        : "${ASTERION_QAIRT_LOCAL_LICENSE_ACK:?Explicitly acknowledge the licensed local QAIRT packaging terms}"
        test "$ASTERION_QAIRT_LOCAL_LICENSE_ACK" = 1
        command -v python3 >/dev/null
    else
        : "${QNN_DSP_LIB_DIR:?Set QNN_DSP_LIB_DIR to the actual target HTP skeleton directory}"
        test -d "$QNN_DSP_LIB_DIR"
    fi
fi

sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [[ -z "$sdk" && -f "$repo/local.properties" ]]; then
    sdk=$(sed -n 's/^sdk\.dir=//p' "$repo/local.properties" | head -n 1)
fi
test -n "$sdk" || { echo 'Set ANDROID_HOME to build the shared Asterion runtime'; exit 2; }
export ANDROID_NDK_HOME=${NEXUS_ANDROID_NDK_HOME:-"$sdk/ndk/26.3.11579264"}
export ANDROID_JAR="$sdk/platforms/android-36/android.jar"
if [[ ! -d "$ANDROID_NDK_HOME/toolchains/llvm" ]]; then
    echo 'Install the authorized Android NDK locally before a qualified build' >&2
    exit 2
fi
test -f "$ANDROID_JAR"
case "$(uname -s)" in
    Darwin*) export ANDROID_NDK_HOST=darwin-x86_64 ;;
    MINGW*|MSYS*) export ANDROID_NDK_HOST=windows-x86_64 ;;
esac
# Do not install a different toolchain as a side effect of the build.
for target in aarch64-linux-android x86_64-linux-android; do
    target_dir=$(rustc --target "$target" --print target-libdir)
    test -d "$target_dir" || { echo "Install the local Rust target $target first" >&2; exit 2; }
done
mkdir -p "$output"
export CARGO_TARGET_DIR="$(cd "$output" && pwd)/cargo"
bash "$source_dir/native/android/build.sh" "$output" arm64-v8a x86_64
