"""Build the exact gitlinked Asterion runtime on the Windows release worker.

Equivalent targets, API level and locked crate graph to build_asterion_runtime.sh.
No prebuilt runtime fallback, no signer access, and no global toolchain installation.
"""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ABIS = {"arm64-v8a": ("aarch64-linux-android", 183),
        "x86_64": ("x86_64-linux-android", 62)}
NDK_REV = "26.3.11579264"


def run(args, *, env=None, capture=False, cwd=ROOT, timeout=1800):
    return subprocess.run([str(x) for x in args], cwd=cwd, env=env, check=True,
                          text=True, capture_output=capture, timeout=timeout).stdout


def required(path):
    if not path.is_file():
        raise RuntimeError(f"Required SDK input missing: {path}")
    return path.resolve()


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def exact_submodule(env):
    pin = run(["git", "rev-parse", "HEAD:vendor/asterion-format"],
              env=env, capture=True).strip()
    if not re.fullmatch(r"[a-f0-9]{40}", pin):
        raise RuntimeError("Invalid Asterion gitlink")
    sub = ROOT / "vendor/asterion-format"
    if not (sub / "native/android/build.sh").is_file():
        run(["git", "submodule", "update", "--init", "--depth", "1",
             "--", "vendor/asterion-format"], env=env, timeout=600)
    actual = run(["git", "-C", sub, "rev-parse", "HEAD"], env=env, capture=True).strip()
    top = run(["git", "-C", sub, "rev-parse", "--show-toplevel"],
              env=env, capture=True).strip()
    if actual != pin or Path(top).resolve() != sub.resolve():
        raise RuntimeError(f"Asterion checkout does not match pinned revision {pin}")
    run(["git", "-C", sub, "diff", "--quiet", pin, "--", "native"], env=env)
    untracked = run(["git", "-C", sub, "ls-files", "--others",
                     "--exclude-standard", "--", "native"], env=env, capture=True)
    if untracked.strip():
        raise RuntimeError("Unexpected untracked files in pinned native source")
    return sub, pin


def verify_elf(path, machine):
    with path.open("rb") as stream:
        header = stream.read(20)
    if (len(header) != 20 or header[:6] != b"\x7fELF\x02\x01"
            or struct.unpack_from("<H", header, 18)[0] != machine):
        raise RuntimeError(f"Unexpected native ELF identity: {path}")


def main():
    if os.name != "nt":
        raise RuntimeError("Windows runtime builder requires the Windows host")
    if len(sys.argv) != 2:
        raise SystemExit("usage: build_asterion_runtime_windows.py OUTPUT_DIRECTORY")
    out = Path(sys.argv[1]).resolve()
    out.mkdir(parents=True, exist_ok=True)
    env = os.environ.copy()
    env.update(GIT_TERMINAL_PROMPT="0", GIT_LFS_SKIP_SMUDGE="1")
    cargo_bin = Path(env.get("CARGO_HOME", str(Path.home() / ".cargo"))) / "bin"
    if cargo_bin.is_dir():
        env["PATH"] = str(cargo_bin) + os.pathsep + env.get("PATH", "")
    for name in ("rustup", "cargo", "rustc"):
        if not shutil.which(name, path=env.get("PATH")):
            raise RuntimeError(f"Install or expose the existing Rust toolchain: {name}")
    # An external flag override can silently change the target/API.
    if env.get("RUSTFLAGS") or env.get("CARGO_ENCODED_RUSTFLAGS"):
        raise RuntimeError("Remove external RUSTFLAGS overrides for the release SDK")
    sdk_value = env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT")
    if not sdk_value:
        raise RuntimeError("Set ANDROID_HOME to the existing Android SDK")
    sdk = Path(sdk_value)
    ndk = Path(env.get("NEXUS_ANDROID_NDK_HOME", str(sdk / "ndk" / NDK_REV)))
    props = required(ndk / "source.properties").read_text(encoding="utf-8")
    if not re.search(r"^Pkg\.Revision\s*=\s*" + re.escape(NDK_REV) + r"\s*$", props, re.M):
        raise RuntimeError("Wrong Android NDK revision")
    bin_dir = ndk / "toolchains/llvm/prebuilt/windows-x86_64/bin"
    clang = required(bin_dir / "clang.exe")
    ar = required(bin_dir / "llvm-ar.exe")
    strip = required(bin_dir / "llvm-strip.exe")
    android_jar = required(sdk / "platforms/android-36/android.jar")
    jdk = Path(env["JAVA_HOME"])
    javac = required(jdk / "bin/javac.exe")
    jar = required(jdk / "bin/jar.exe")
    sub, pin = exact_submodule(env)
    native = sub / "native"
    lock = required(native / "Cargo.lock")
    source_hash = digest(lock)
    env["CARGO_TARGET_DIR"] = str(out / "cargo")
    toolchain = run(["rustc", "--version", "--verbose"], env=env, capture=True).strip()
    run(["rustup", "target", "add", *[v[0] for v in ABIS.values()]], env=env, timeout=600)
    with tempfile.TemporaryDirectory(prefix="stage-", dir=out) as directory:
        stage = Path(directory)
        hashes = {}
        for abi, (triple, machine) in ABIS.items():
            target_env = env.copy()
            key = triple.replace("-", "_")
            # The NDK's Windows clang wrapper is a batch file; native clang.exe
            # with the same explicit Android API target avoids shell invocation.
            api = f"--target={triple}26"
            target_env[f"CC_{key}"] = str(clang)
            target_env[f"AR_{key}"] = str(ar)
            target_env[f"CFLAGS_{key}"] = api
            target_env[f"CARGO_TARGET_{key.upper()}_LINKER"] = str(clang)
            target_env[f"CARGO_TARGET_{key.upper()}_RUSTFLAGS"] = f"-C link-arg={api}"
            run(["cargo", "build", "--locked", "--release", "--lib",
                 "--target", triple, "--manifest-path", native / "Cargo.toml"],
                env=target_env, cwd=native, timeout=3600)
            lib = required(out / "cargo" / triple / "release/libasterion_store.so")
            dest = stage / "jni" / abi / lib.name
            dest.parent.mkdir(parents=True)
            shutil.copyfile(lib, dest)
            run([strip, "--strip-unneeded", dest], env=env)
            verify_elf(dest, machine)
            hashes[f"jni/{abi}/{lib.name}"] = digest(dest)
        classes = stage / "classes"
        classes.mkdir()
        sources = sorted((native / "android/src/org/asterion/runtime").glob("*.java"))
        if not sources:
            raise RuntimeError("Pinned runtime Java sources missing")
        run([javac, "-source", "8", "-target", "8", "-classpath", android_jar,
             "-d", classes, *sources], env=env)
        classes_jar = stage / "classes.jar"
        run([jar, "cf", classes_jar, "-C", classes, "."], env=env)
        with zipfile.ZipFile(classes_jar) as archive:
            if archive.testzip() is not None or not any(
                n.startswith("org/asterion/runtime/") and n.endswith(".class")
                for n in archive.namelist()
            ):
                raise RuntimeError("Invalid runtime classes.jar")
        manifest = required(native / "android/AndroidManifest.xml")
        shutil.copyfile(manifest, stage / "AndroidManifest.xml")
        hashes["classes.jar"] = digest(classes_jar)
        hashes["AndroidManifest.xml"] = digest(stage / "AndroidManifest.xml")
        candidate = stage / "asterion-runtime.aar"
        with zipfile.ZipFile(candidate, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            for name in sorted(hashes):
                archive.write(stage / name, name)
        with zipfile.ZipFile(candidate) as archive:
            if archive.testzip() is not None or set(archive.namelist()) != set(hashes):
                raise RuntimeError("AAR assembly failed validation")
        if digest(lock) != source_hash:
            raise RuntimeError("Locked crate graph changed during build")
        # Fail closed if source was changed concurrently during compilation.
        if exact_submodule(env)[1] != pin:
            raise RuntimeError("Runtime revision changed during compilation")
        receipt = {"runtime_revision": pin, "cargo_lock_sha256": source_hash,
                   "rustc": toolchain, "ndk_revision": NDK_REV, "api": 26,
                   "components": hashes, "aar_sha256": digest(candidate)}
        receipt_path = stage / "asterion-runtime-receipt.json"
        receipt_path.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
        candidate.replace(out / candidate.name)
        receipt_path.replace(out / receipt_path.name)
        print("ASTERION_RUNTIME_AAR_VERIFIED", json.dumps(receipt, sort_keys=True), flush=True)


if __name__ == "__main__":
    main()
