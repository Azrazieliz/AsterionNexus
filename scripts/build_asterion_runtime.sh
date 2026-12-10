#!/usr/bin/env bash
set -euo pipefail
python_bin=${ASTERION_PYTHON:-python3}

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
# Select the existing upstream build profile. The phone host must never
# be sent through the desktop NDK or asked to build an unrelated ABI.
profile=${ASTERION_ANDROID_HOST:-}
if [[ -z "$profile" ]]; then
    if [[ "$(uname -m)" == aarch64 && -n "${PREFIX:-}" && "$(uname -o 2>/dev/null || true)" == Android ]]; then
        profile=phone
    else
        profile=ndk
    fi
fi
export ASTERION_ANDROID_HOST="$profile"
case "$profile" in
    phone|ndk) ;;
    *) echo "Unsupported Asterion host profile: $profile" >&2; exit 2 ;;
esac
: "${ASTERION_QAIRT_LOCAL_LICENSE_ACK:?Explicitly acknowledge the licensed local QAIRT packaging terms}"
test "$ASTERION_QAIRT_LOCAL_LICENSE_ACK" = 1
command -v "$python_bin" >/dev/null
test -f "$source_dir/native/android/package_qairt.py"
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [[ -z "$sdk" && -f "$repo/local.properties" ]]; then
    sdk=$(sed -n 's/^sdk\.dir=//p' "$repo/local.properties" | head -n 1)
fi
test -n "$sdk" || { echo 'Set ANDROID_HOME to the installed Nexus Android SDK'; exit 2; }
# Match Nexus compileSdk; preserve application target SDK and signing identity.
export ANDROID_JAR="$sdk/platforms/android-36/android.jar"
test -f "$ANDROID_JAR"
if [[ "$profile" == phone ]]; then
    [[ "$(uname -m)" == aarch64 && -n "${PREFIX:-}" && "$(uname -o 2>/dev/null || true)" == Android ]] || {
        echo 'Phone profile requires the local ARM64/Bionic Android host' >&2; exit 2;
    }
    export QNN_SDK_ARCHIVE=${QNN_SDK_ARCHIVE:-/sdcard/Download/v2.50.40.260831.zip}
    test -f "$QNN_SDK_ARCHIVE" || { echo 'Provide the exact licensed local QAIRT archive'; exit 2; }
    # Upstream validates the real Bionic tools, archive, offline locked
    # dependency graph and packaged ELF closure. No SDK/library installation.
    abis=(arm64-v8a)
else
    : "${QNN_SDK_ROOT:?Set QNN_SDK_ROOT to the licensed installed QAIRT SDK}"
    test -d "$QNN_SDK_ROOT/include/QNN"
    export ANDROID_NDK_HOME=${NEXUS_ANDROID_NDK_HOME:-${ANDROID_NDK_HOME:-"$sdk/ndk/26.3.11579264"}}
    test -d "$ANDROID_NDK_HOME/toolchains/llvm" || {
        echo 'Install the authorized Android NDK locally before a qualified build' >&2; exit 2;
    }
    case "$(uname -s)" in
        Darwin*) export ANDROID_NDK_HOST=darwin-x86_64 ;;
        MINGW*|MSYS*) export ANDROID_NDK_HOST=windows-x86_64 ;;
    esac
    for target in aarch64-linux-android x86_64-linux-android; do
        target_dir=$(rustc --target "$target" --print target-libdir)
        test -d "$target_dir" || { echo "Install the local Rust target $target first" >&2; exit 2; }
    done
    abis=(arm64-v8a x86_64)
fi
mkdir -p "$output"
export CARGO_TARGET_DIR="$(cd "$output" && pwd)/cargo"
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) export CARGO_TARGET_DIR="$(cygpath -m "$CARGO_TARGET_DIR")" ;;
esac
export ASTERION_PYTHON="$python_bin"
bash "$source_dir/native/android/build.sh" "$output" "${abis[@]}"
# The private handoff binds the actual produced AAR and the upstream ELF
# receipt to the exact submodule revision. It is not a competence or
# independent device qualification receipt.
"$python_bin" "$repo/scripts/admit_asterion_runtime.py" record "$repo" "$output" "$profile"
