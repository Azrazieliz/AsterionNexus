#!/usr/bin/env bash
# Exact upstream Java API source qualification only. No native build,
# AAR, QAIRT/license acknowledgement, package, installation or deployment.
set -euo pipefail
out=${1:?Source verification JAR output required}
root=$(cd "$(dirname "$0")/.." && pwd)
source_dir="$root/vendor/asterion-format"
python_bin=${ASTERION_PYTHON:-python3}
"$python_bin" "$root/scripts/admit_asterion_runtime.py" check-source "$root"
expected=$(git -C "$root" rev-parse HEAD:vendor/asterion-format)
test "$(git -C "$root" cat-file -t "$expected")" = tree
test "$(git -C "$source_dir" rev-parse --show-prefix)" = vendor/asterion-format/
test -z "$(git -C "$source_dir" status --porcelain --untracked-files=normal -- native/android/src)"
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
test -n "$sdk"
jar_file="$sdk/platforms/android-36/android.jar"
test -s "$jar_file"
mapfile -t sources < <(find "$source_dir/native/android/src/org/asterion/runtime" -type f -name '*.java' -print | sort)
test "${#sources[@]}" -gt 0
mkdir -p "$(dirname "$out")"
stage=$(mktemp -d "$(dirname "$out")/source-check.XXXXXXXX")
trap 'rm -rf "$stage"' EXIT
mkdir "$stage/classes"
echo "Compiling ${#sources[@]} actual upstream Java files at $expected for source verification only"
javac --release 8 -classpath "$jar_file" -d "$stage/classes" "${sources[@]}"
jar cf "$stage/runtime-java-only.jar" -C "$stage/classes" .
# Recheck the exact clean source and inspect the actual Java 8 method tables.
# The paired private lowering still needs a separately admitted native build.
"$python_bin" "$root/scripts/admit_asterion_runtime.py" check-compiled-bridge "$root" "$stage/runtime-java-only.jar"
mv "$stage/runtime-java-only.jar" "$out"
sha256sum "$out"
