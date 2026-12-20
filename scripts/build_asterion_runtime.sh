#!/usr/bin/env bash
set -euo pipefail
python_bin=${ASTERION_PYTHON:-python3}

output=${1:?AAR output directory required}
repo=$(cd "$(dirname "$0")/.." && pwd)
source_dir="$repo/vendor/asterion-format"
# Check the committed and staged gitlink before touching an existing
# checkout. Prepare only the exact clean, production Files source.
"$python_bin" "$repo/scripts/admit_asterion_runtime.py" prepare-source "$repo"
export ASTERION_EXPECTED_SOURCE_REVISION="$(git -C "$repo" rev-parse HEAD:vendor/asterion-format)"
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
    phone|ndk|ndk-arm64) ;;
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
    if [[ -z "${QNN_SDK_ROOT:-}" ]]; then
        : "${QNN_SDK_ARCHIVE:?Set QNN_SDK_ROOT or provide the exact licensed QAIRT ZIP in QNN_SDK_ARCHIVE}"
        test -f "$QNN_SDK_ARCHIVE" || { echo 'The selected local QAIRT archive does not exist' >&2; exit 2; }
        # Use the same digest- and member-checked upstream extraction as
        # the phone host. Never extract the SDK into a source repository.
        qairt_stage=$(mktemp -d "${TMPDIR:-/tmp}/nexus-qairt.XXXXXXXX")
        trap 'rm -rf -- "$qairt_stage"' EXIT
        "$python_bin" "$source_dir/native/android/package_qairt.py" extract "$QNN_SDK_ARCHIVE" "$qairt_stage/sdk"
        export QNN_SDK_ROOT="$qairt_stage/sdk"
        case "$(uname -s)" in
            MINGW*|MSYS*|CYGWIN*) export QNN_SDK_ROOT="$(cygpath -m "$QNN_SDK_ROOT")" ;;
        esac
    fi
    test -d "$QNN_SDK_ROOT/include/QNN"
    export ANDROID_NDK_HOME=${NEXUS_ANDROID_NDK_HOME:-${ANDROID_NDK_HOME:-"$sdk/ndk/26.3.11579264"}}
    test -d "$ANDROID_NDK_HOME/toolchains/llvm" || {
        echo 'Install the authorized Android NDK locally before a qualified build' >&2; exit 2;
    }
    case "$(uname -s)" in
        Darwin*) export ANDROID_NDK_HOST=darwin-x86_64 ;;
        MINGW*|MSYS*) export ANDROID_NDK_HOST=windows-x86_64 ;;
    esac
    targets=(aarch64-linux-android)
    abis=(arm64-v8a)
    if [[ "$profile" == ndk ]]; then
        targets+=(x86_64-linux-android)
        abis+=(x86_64)
    fi
    for target in "${targets[@]}"; do
        target_dir=$(rustc --target "$target" --print target-libdir)
        test -d "$target_dir" || { echo "Install the local Rust target $target first" >&2; exit 2; }
    done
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
