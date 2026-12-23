#!/usr/bin/env bash
# Build the native runtime AAR using the installed Android NDK, Android platform and JDK.
set -euo pipefail
python_bin=${ASTERION_PYTHON:-python3}
windows_ndk=0
here=$(cd "$(dirname "$0")" && pwd)
# Nexus invokes this script directly from its vendor gitlink. Read the
# committed parent pin, never a floating branch or the submodule's own HEAD.
# Standalone builds use the explicit pin; unpinned exports remain provisional.
source_expected=${ASTERION_EXPECTED_SOURCE_REVISION:-}
source_tree=
source_root=$(cd -P "$here/../.." && pwd)
source_host=
if [[ "$source_root" == */vendor/asterion-format && -e "$source_root/.git" ]] && command -v git >/dev/null; then
 source_host=$(git -C "$source_root" rev-parse --show-superproject-working-tree)
 if [[ -n "$source_host" ]]; then
  [[ "$(cd -P "$source_host/vendor/asterion-format" && pwd)" == "$source_root" ]] || {
   echo "Unexpected parent checkout for the Asterion runtime" >&2; exit 2; }
 fi
fi
verify_source_checkpoint() {
 # A monorepo build uses the committed Files subtree itself as the
 # content-addressed runtime identity. App-only commits do not invalidate
 # a prepared native runtime; any native-source edit does.
 if [[ "$source_root" == */vendor/asterion-format && ! -e "$source_root/.git" ]] && command -v git >/dev/null; then
  local parent prefix observed mode dirty
  parent=$(git -C "$source_root" rev-parse --show-toplevel)
  prefix=$(git -C "$source_root" rev-parse --show-prefix)
  [[ "$prefix" == vendor/asterion-format/ && "$(cd -P "$parent/vendor/asterion-format" && pwd)" == "$source_root" ]] || {
   echo "Unexpected Nexus Files source directory" >&2; exit 2; }
  observed=$(git -C "$parent" rev-parse --verify HEAD:vendor/asterion-format)
  mode=$(git -C "$parent" ls-tree HEAD -- vendor/asterion-format)
  dirty=$(git -C "$parent" status --porcelain=v1 --untracked-files=all --ignore-submodules=none -- vendor/asterion-format)
  [[ -n "$source_expected" ]] || source_expected=$observed
  [[ "$mode" == "$(printf '040000 tree %s\tvendor/asterion-format' "$observed")" && "$observed" == "$source_expected" && -z "$dirty" ]] || {
   echo "Nexus Files source differs from the exact clean committed tree" >&2; exit 2; }
  [[ -z "$source_tree" || "$source_tree" == "$observed" ]] || { echo "Nexus Files tree changed during build" >&2; exit 2; }
  source_tree=$observed
  return 0
 fi
 if [[ -n "$source_host" ]]; then
  local pinned
  pinned=$(git -C "$source_host" rev-parse --verify HEAD:vendor/asterion-format)
  [[ -n "$source_expected" ]] || source_expected=$pinned
  [[ "$pinned" == "$source_expected" && "$(git -C "$source_host" ls-tree HEAD -- vendor/asterion-format)" == "$(printf '160000 commit %s\tvendor/asterion-format' "$pinned")" ]] || {
   echo "Expected Asterion runtime differs from the committed parent gitlink" >&2; exit 2; }
 fi
 [[ -n "$source_expected" ]] || return 0
 [[ "$source_expected" =~ ^[0-9a-f]{40}$ ]] || { echo "Expected Asterion source must be a full Git commit" >&2; exit 2; }
 command -v git >/dev/null || { echo "Pinned Asterion runtime builds require local Git" >&2; exit 2; }
 local root_prefix observed observed_tree dirty
 root_prefix=$(git -C "$source_root" rev-parse --show-prefix)
 observed=$(git -C "$source_root" rev-parse --verify 'HEAD^{commit}')
 observed_tree=$(git -C "$source_root" rev-parse --verify 'HEAD^{tree}')
 dirty=$(git -C "$source_root" status --porcelain=v1 --untracked-files=all --ignore-submodules=none)
 [[ -z "$root_prefix" && "$observed" == "$source_expected" && -z "$dirty" ]] || {
  echo "Asterion vendor checkout is not the exact clean requested source revision; keep build output outside its tracked source" >&2
  exit 2
 }
 [[ -z "$source_tree" || "$source_tree" == "$observed_tree" ]] || { echo "Asterion source tree changed during build" >&2; exit 2; }
 source_tree=$observed_tree
}
verify_source_checkpoint
# The phone profile uses the qualified ARM64/Bionic host, not a Linux x86_64
# NDK executable. No network resolution, device installation or signing here.
profile=${ASTERION_ANDROID_HOST:-}
if [[ -z "$profile" ]]; then
 if [[ "$(uname -m)" == aarch64 && -n "${PREFIX:-}" && "$(uname -o)" == Android ]]; then profile=phone; else profile=ndk; fi
fi
case "$profile" in
 phone)
  [[ "$(uname -m)" == aarch64 && -n "${PREFIX:-}" ]] || { echo "phone profile requires local ARM64/Bionic Termux" >&2; exit 2; }
  export JAVA_HOME=${JAVA_HOME:-"$PREFIX/lib/jvm/java-25-openjdk"}
  export PATH="$JAVA_HOME/bin:$PATH"
  jar_file=${ANDROID_JAR:-"$HOME/asterion-probe-sdk/android.jar"}
  ;;
 ndk)
  ndk=${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to an installed NDK}
  jar_file=${ANDROID_JAR:-${ANDROID_HOME:-}/platforms/android-35/android.jar}
  ;;
 *) echo "Unsupported Android host profile $profile" >&2; exit 2;;
esac
[[ -f "$jar_file" ]] || { echo "Provide the locally installed Android Java platform (standalone API 35 or the host's ANDROID_JAR)" >&2; exit 2; }
[[ "${ASTERION_QAIRT_LOCAL_LICENSE_ACK:-}" == 1 ]] || { echo "Review QAIRT license/packaging terms and explicitly acknowledge permitted local packaging" >&2; exit 2; }
out=${1:-"$here/build"}
shift || true
mkdir -p "$out"; out=$(cd "$out" && pwd)
retry_stage=${ASTERION_NDK_RETRY_STAGE:-}
if [[ -n "$retry_stage" ]]; then
 # Preserve Cargo's absolute native link path when repairing an exact
 # Windows build. Rebuild the stage contents; never adopt a preexisting
 # directory or reuse a previous runtime binary.
 case "$(uname -s)" in
  MINGW*|MSYS*) ;;
  *) echo "A named retry stage is only supported for the Windows NDK" >&2; exit 2 ;;
 esac
 [[ "$profile" == ndk && -n "$source_expected" && "$retry_stage" =~ ^stage[.][A-Za-z0-9]{6}$ ]] || {
  echo "A named retry stage requires an exact pinned runtime and a generated stage basename" >&2
  exit 2
 }
 stage="$out/$retry_stage"
 mkdir -- "$stage" || { echo "Refusing an occupied NDK retry stage" >&2; exit 2; }
else
 stage=$(mktemp -d "$out/stage.XXXXXX")
fi
trap 'rm -rf "$stage"' EXIT
abis=("$@")
if (( ${#abis[@]} == 0 )); then
 if [[ "$profile" == phone ]]; then abis=(arm64-v8a); else abis=(arm64-v8a x86_64); fi
fi
api=${ASTERION_ANDROID_API:-26}
[[ "$api" =~ ^[0-9]+$ && "$api" -ge 26 && "$api" -le 37 ]] || { echo "Unsupported Android native API" >&2; exit 2; }
if [[ "$profile" == phone ]]; then
 [[ "${abis[*]}" == arm64-v8a ]] || { echo "Phone build supports its actual arm64-v8a ABI only" >&2; exit 2; }
 tool_bin="$PREFIX/bin"
 for tool in clang clang++ llvm-ar llvm-strip llvm-readelf glslc python3 rustc cargo javac jar; do command -v "$tool" >/dev/null || { echo "Missing local phone-host tool: $tool" >&2; exit 2; }; done
 [[ "$(rustc -vV | sed -n 's/^host: //p')" == aarch64-linux-android ]] || { echo "Local Android Rust host is required" >&2; exit 2; }
 glslc=${GLSLC:-"$tool_bin/glslc"}
 qnn_sdk="$stage/qairt"
 # Only the owner's exact local archive; no SDK material enters the repository.
 "$python_bin" "$here/package_qairt.py" extract "${QNN_SDK_ARCHIVE:-/sdcard/Download/v2.50.40.260831.zip}" "$qnn_sdk"
else
 tool_bin="$ndk/toolchains/llvm/prebuilt/${ANDROID_NDK_HOST:-linux-x86_64}/bin"
 glslc=${GLSLC:-$ndk/shader-tools/${ANDROID_NDK_HOST:-linux-x86_64}/glslc}
 qnn_sdk=${QNN_SDK_ROOT:?Set QNN_SDK_ROOT to the licensed installed QAIRT SDK}
 case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) windows_ndk=1 ;; esac
fi
# The phone-qualified cooperative extension postdates some NDK headers.
# Use an explicitly installed official Vulkan-Headers include root if required;
# do not silently compile the cooperative path out of the driver.
vulkan_include=()
if [[ -n "${ASTERION_VULKAN_HEADERS:-}" ]]; then
 vulkan_headers="$ASTERION_VULKAN_HEADERS"
 vulkan_include=(-I"$vulkan_headers")
elif [[ "$profile" == phone ]]; then
 vulkan_headers="$PREFIX/include"
else
 vulkan_headers="$(dirname "$tool_bin")/sysroot/usr/include"
fi
test -f "$vulkan_headers/vulkan/vulkan_core.h"
if [[ "${ASTERION_COOPERATIVE_SHADERS:-1}" == 1 ]]; then
 grep -Eq '^#define VK_KHR_cooperative_matrix 1' "$vulkan_headers/vulkan/vulkan_core.h" || {
  echo "Use current official Vulkan-Headers via ASTERION_VULKAN_HEADERS; cooperative functionality must not be silently removed" >&2; exit 2; }
fi
export ASTERION_VULKAN_HEADER_DIGEST=$("$python_bin" -c 'import hashlib,pathlib,sys; root=pathlib.Path(sys.argv[1]); h=hashlib.sha256(); files=sorted(p for name in ("vulkan","vk_video") for p in (root/name).rglob("*.h") if p.is_file()); assert files; [(h.update(p.relative_to(root).as_posix().encode("utf-8")+b"\x00"),h.update(len(p.read_bytes()).to_bytes(8,"little")),h.update(p.read_bytes())) for p in files]; print(h.hexdigest())' "$vulkan_headers")
# The final WP09 integrated dependency closure must already be resolved and
# available locally. Never edit Cargo.lock or install dependencies here.
cargo_flags=(--locked)
fixture_defines=()
if [[ "$profile" == phone ]]; then cargo_flags+=(--offline); fi
if [[ "${ASTERION_PHONE_QUALIFICATION_FIXTURES:-0}" == 1 ]]; then
 [[ "$profile" == phone ]] || { echo "Phone qualification must be built on the phone" >&2; exit 2; }
 cargo_flags+=(--features phone-qualification-fixtures)
 fixture_defines+=(-DASTERION_PHONE_QUALIFICATION_FIXTURES=1)
fi
# Numerical qualifications bind the actual Rust toolchain and flags as well as
# the owned source digest. These are captured only by this future build.
rust_build_identity=$(rustc --version --verbose)
# The installed NDK compiler may predate GL_KHR_cooperative_matrix.
# An explicitly selected Khronos glslang executable is an alternative compiler,
# never a request to drop the cooperative variants. The generated SPIR-V bytes
# remain part of the driver fingerprint.
if [[ -n "${ASTERION_GLSLANG:-}" ]]; then
 [ -x "$ASTERION_GLSLANG" ] || { echo "Selected glslang executable is unavailable" >&2; exit 2; }
else
 [ -x "$glslc" ] || { echo "Set GLSLC to the installed Vulkan shader compiler" >&2; exit 2; }
fi
compile_shader(){
 local target=$1 input=$2 output=$3
 shift 3
 if [[ -n "${ASTERION_GLSLANG:-}" ]]; then
   "$ASTERION_GLSLANG" -V --target-env "$target" -Os "$@" "$input" -o "$output"
 else
   "$glslc" --target-env="$target" -O "$@" "$input" -o "$output"
 fi
}
compile_shader vulkan1.1 "$here/../acceleration/shaders/tensor.comp" "$stage/tensor.spv"
cooperative=()
if [[ "${ASTERION_COOPERATIVE_SHADERS:-1}" == 1 ]]; then
 for mode in 0 1 2; do
   compile_shader vulkan1.2 "$here/../acceleration/shaders/cooperative.comp" "$stage/coop$mode.spv" -DMODE="$mode"
   cooperative+=("$stage/coop$mode.spv")
 done
 compile_shader vulkan1.2 "$here/../acceleration/shaders/cooperative.comp" "$stage/coop-padded.spv" -DPADDED=1
 cooperative+=("$stage/coop-padded.spv")
fi
"$python_bin" "$here/../acceleration/embed_spirv.py" "$stage/tensor.spv" "$stage/tensor_spv.h" "${cooperative[@]}"
for abi in "${abis[@]}"; do
 case "$abi" in arm64-v8a) triple=aarch64-linux-android ;; x86_64) triple=x86_64-linux-android ;; *) echo "Unsupported ABI $abi" >&2; exit 2 ;; esac
 if [[ "$profile" == phone ]]; then
   # Cargo and the C dependency build need actual executable linker wrappers.
   # The Termux compiler provides the installed Bionic sysroot.
   cc="$stage/cc-android"; cxx="$stage/cxx-android"
   printf '#!/usr/bin/env bash\nexec "%s/clang" --target=%s%s "$@"\n' "$tool_bin" "$triple" "$api" > "$cc"
   printf '#!/usr/bin/env bash\nexec "%s/clang++" --target=%s%s "$@"\n' "$tool_bin" "$triple" "$api" > "$cxx"
   chmod 700 "$cc" "$cxx"
 else
   cc="$tool_bin/${triple}${api}-clang"
   cxx="$tool_bin/${triple}${api}-clang++"
 fi
 rust_libdir=$(rustc --target "$triple" --print target-libdir)
 [[ -d "$rust_libdir" ]] || { echo "Rust target libraries must already be locally installed: $triple" >&2; exit 2; }
 mkdir -p "$stage/jni/$abi"
 "$cxx" -std=c++17 -O3 -fPIC -shared -static-libstdc++ "${fixture_defines[@]}" -Wl,-soname,libasterion_accel.so -Wl,-z,max-page-size=16384 -Wl,--no-undefined \
   "${vulkan_include[@]}" -I"$qnn_sdk/include/QNN" -I"$stage" -I"$here/../acceleration" \
   "$here/../acceleration/driver.cpp" "$here/../acceleration/qnn.cpp" \
   -lvulkan -ldl -llog -o "$stage/jni/$abi/libasterion_accel.so"
 if [[ "$abi" == arm64-v8a ]]; then
   "$python_bin" "$here/package_qairt.py" package "$qnn_sdk" "$stage"
 fi
 cargo_key=${triple//-/_}
 cargo_cc=$cc; cargo_cxx=$cxx; cargo_ar="$tool_bin/llvm-ar"; native_link_dir="$stage/jni/$abi"
 if (( windows_ndk )); then
   # Bash can invoke the NDK shell wrappers, but Windows Rust/cc spawn
   # native processes and require the actual Windows command wrappers.
   cargo_cc=$(cygpath -m "$cc.cmd")
   cargo_cxx=$(cygpath -m "$cxx.cmd")
   cargo_ar=$(cygpath -m "$tool_bin/llvm-ar.exe")
   native_link_dir=$(cygpath -m "$native_link_dir")
   test -f "$cargo_cc" && test -f "$cargo_cxx" && test -f "$cargo_ar"
 fi
 env "RUSTFLAGS=${RUSTFLAGS:-} -L native=$native_link_dir -C link-arg=-Wl,-z,max-page-size=16384" "ASTERION_NUMERIC_RUST_BUILD=$rust_build_identity" "ASTERION_NUMERIC_RUST_FLAGS=${RUSTFLAGS:-};target=$triple;profile=release" "CC_$cargo_key=$cargo_cc" "AR_$cargo_key=$cargo_ar" "CXX_$cargo_key=$cargo_cxx" "CARGO_TARGET_${cargo_key^^}_LINKER=$cargo_cc" \
   cargo build "${cargo_flags[@]}" --release --lib --target "$triple" --manifest-path "$here/../Cargo.toml"
 mkdir -p "$stage/jni/$abi"
 cp "${CARGO_TARGET_DIR:-$here/../target}/$triple/release/libasterion_store.so" "$stage/jni/$abi/"
 "$tool_bin/llvm-strip" --strip-unneeded "$stage/jni/$abi/libasterion_store.so"
done
mkdir -p "$stage/classes" "$stage/assets"
javac --release 8 -classpath "$jar_file" -d "$stage/classes" "$here"/src/org/asterion/runtime/*.java
(cd "$stage/classes" && jar cf "$stage/classes.jar" .)
cp "$here/AndroidManifest.xml" "$stage/"
# The ELF closure is checked against packaged files and public Android
# libraries; a Termux-private library or vendor namespace bypass is refused.
readelf="$tool_bin/llvm-readelf"
if (( windows_ndk )); then readelf=$(cygpath -m "$tool_bin/llvm-readelf.exe"); fi
verify_source_checkpoint
source_receipt=()
if [[ -n "$source_expected" ]]; then source_receipt=("$source_expected" "$source_tree"); fi
"$python_bin" "$here/package_qairt.py" receipt "$stage" "$readelf" "$profile" "$api" "$here/../Cargo.lock" "$jar_file" "${source_receipt[@]}"
(cd "$stage" && jar cf "$stage/sdk.aar" AndroidManifest.xml classes.jar jni assets)
mv "$stage/sdk.aar" "$out/asterion-runtime.aar"
cp "$stage/assets/asterion/native-build-receipt.json" "$out/native-build-receipt.json"
sha256sum "$out/asterion-runtime.aar" > "$out/asterion-runtime.aar.sha256"
# AARs have no APK signer. The host must preserve its installed signing
# identity, merge the public FastRPC declarations, and package JNI and assets.
