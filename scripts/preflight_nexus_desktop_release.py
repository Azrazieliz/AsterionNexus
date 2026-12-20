#!/usr/bin/env python3
"""Find missing local inputs before starting a licensed Nexus build.

No downloads, installations, Gradle invocation or credential disclosure.
Presence is not admission: the existing hash, ABI and signer checks still run.
"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--stage", choices=("link", "release"), default="release")
    args = parser.parse_args()
    root = args.root.resolve()

    def file(path):
        return bool(path) and Path(path).is_file() and Path(path).stat().st_size > 0

    def env_path(name):
        return os.environ.get(name) or None

    missing = []

    def need(check, message):
        if not check:
            missing.append(message)

    def git(*command):
        return subprocess.run(["git", "-C", str(root), *command], capture_output=True,
                              text=True, check=True).stdout.strip()

    need(file(root / "scripts/admit_asterion_runtime.py"), "An actual Nexus source checkout.")
    try:
        link = git("rev-parse", "HEAD:vendor/asterion-format")
        files = subprocess.run(["git", "-C", str(root / "vendor/asterion-format"), "rev-parse", "HEAD"],
                               capture_output=True, text=True, check=True).stdout.strip()
        need(files == link, "The exact Files submodule pinned by this Nexus commit.")
    except (OSError, subprocess.CalledProcessError):
        missing.append("The exact Files submodule pinned by this Nexus commit.")

    try:
        # Same committed+staged gitlink, tree, actual bytes and SDK as admission;
        # never initialize or modify this checkout from a read-only preflight.
        import admit_asterion_runtime as runtime
        runtime.source_lock(root, runtime.pin(root))
        runtime.platform(root)
    except (OSError, ValueError, KeyError, subprocess.CalledProcessError, zipfile.BadZipFile) as error:
        missing.append("Runtime source/platform preflight: " + str(error))

    sdk = env_path("ANDROID_HOME") or env_path("ANDROID_SDK_ROOT")
    if not sdk:
        properties = root / "local.properties"
        if properties.is_file():
            for line in properties.read_text(encoding="utf-8").splitlines():
                if line.startswith("sdk.dir="):
                    sdk = line.split("=", 1)[1].replace("\\:", ":").replace("\\\\", "\\")
                    break
    need(bool(sdk) and file(Path(sdk) / "platforms/android-36/android.jar"), "Android SDK platform 36.")
    ndk = env_path("NEXUS_ANDROID_NDK_HOME") or env_path("ANDROID_NDK_HOME")
    if not ndk and sdk:
        ndk = Path(sdk) / "ndk/26.3.11579264"
    need(bool(ndk) and (Path(ndk) / "toolchains/llvm").is_dir(), "A configured desktop Android NDK.")
    need(shutil.which("java") is not None, "A JDK available on PATH.")
    prepared = env_path("ASTERION_PREPARED_RUNTIME_DIR")
    if prepared and args.stage == "release":
        need(Path(prepared).is_dir(), "The private prepared native runtime directory.")
        if env_path("ASTERION_PREPARED_RUNTIME_PROFILE") in ("ndk", "ndk-arm64"):
            need(bool(env_path("ASTERION_PREPARED_RUNTIME_AAR_SHA256") and
                      env_path("ASTERION_PREPARED_RUNTIME_RECEIPT_SHA256")),
                 "The exact private NDK AAR and receipt hashes for reuse.")
    else:
        qnn_root = env_path("QNN_SDK_ROOT")
        qnn_archive = env_path("QNN_SDK_ARCHIVE")
        need((bool(qnn_root) and file(Path(qnn_root) / "include/QNN/QnnInterface.h")) or
             (not qnn_root and file(qnn_archive)), "The installed QAIRT SDK or exact private QAIRT ZIP.")
        need(env_path("ASTERION_QAIRT_LOCAL_LICENSE_ACK") == "1", "The local QAIRT packaging acknowledgement.")
        need(shutil.which("rustc") is not None, "The Android Rust compiler toolchain.")

    if args.stage == "release":
        need(shutil.which("gradle") is not None, "The authorised Gradle installation on PATH.")
        for relative, label in [
            ("fusion/src/main/assets/bundled_wd_vit_v3.zip", "Core tagger bundle"),
            ("fusion/src/main/assets/bundled_ppocrv5_cjk.zip", "Chinese/Japanese OCR bundle"),
            ("fusion/src/main/assets/bundled_ppocrv5_korean.zip", "Korean OCR bundle"),
            ("fusion/src/main/assets/bundled_anime_person_v11_n.onnx", "Artwork subject detector"),
            ("app/src/main/assets/video-models/transnetv2.onnx", "Scene-cut model"),
            ("app/src/main/assets/video-models/transnetv2.json", "Scene-cut model manifest"),
            ("app/src/main/assets/video-models/LICENSE-TransNetV2.txt", "Scene-cut model license"),
            ("app/src/main/cpp/third_party/sentencepiece/CMakeLists.txt", "Native SentencePiece source"),
        ]:
            need(file(root / relative), label + ".")
        for code in ("ja", "ko"):
            model = root / "app/src/main/assets/translation-models" / code
            names = ("manifest.json", "encoder.onnx", "decoder.onnx", "source.spm",
                     "target.spm", "vocab.json", "config.json")
            absent = [name for name in names if not file(model / name)]
            need(not absent, "Offline translation " + code + ": " + ", ".join(absent) + ".")
        print("A signed update still requires the retained Nexus signer. No signing material was opened.")
    if missing:
        print("Missing local inputs:")
        print("\n".join("  - " + message for message in missing))
        return 2
    print("Local inputs are present. Exact runtime, asset and signer admission are still required.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
