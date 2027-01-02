#!/usr/bin/env python3
"""Find missing local inputs before starting a licensed Nexus build.

No downloads, installations, Gradle invocation or credential disclosure.
Presence is not admission: the existing hash, ABI and signer checks still run.
"""
import argparse
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys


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
        tree = git("rev-parse", "HEAD:vendor/asterion-format")
        need(git("cat-file", "-t", tree) == "tree" and not git("status", "--porcelain", "--untracked-files=all", "--", "vendor/asterion-format")
             and not (root / "vendor/asterion-format/.git").exists(),
             "The exact clean Files source committed inside Nexus.")
    except (OSError, subprocess.CalledProcessError):
        missing.append("The exact clean Files source committed inside Nexus.")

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
        profile = env_path("ASTERION_PREPARED_RUNTIME_PROFILE") or "phone"
        need(profile in {"phone", "ndk", "ndk-arm64"}, "A supported private runtime profile.")
        if profile in {"ndk", "ndk-arm64"}:
            need(all(re.fullmatch(r"[a-f0-9]{64}", env_path(name) or "") for name in
                     ("ASTERION_PREPARED_RUNTIME_AAR_SHA256", "ASTERION_PREPARED_RUNTIME_RECEIPT_SHA256")),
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
            ("fusion/src/main/assets/bundled_ppocrv5_cjk.zip", "Chinese/Japanese OCR bundle"),
            ("fusion/src/main/assets/bundled_ppocrv5_korean.zip", "Korean OCR bundle"),
            ("app/src/main/assets/video-models/transnetv2.onnx", "Scene-cut model"),
            ("app/src/main/assets/video-models/transnetv2.json", "Scene-cut model manifest"),
            ("app/src/main/assets/video-models/LICENSE-TransNetV2.txt", "Scene-cut model license"),
            ("app/src/main/cpp/third_party/sentencepiece/CMakeLists.txt", "Native SentencePiece source"),
            ("app/src/main/assets/yt_dlp-2026.10.26-py3-none-any.whl", "Pinned original extractor wheel"),
        ]:
            need(file(root / relative), label + ".")
        for code in ("ja", "ko", "zh"):
            model = root / "app/src/main/assets/translation-models" / code
            names = ("manifest.json", "encoder.onnx", "decoder.onnx", "source.spm",
                     "target.spm", "vocab.json", "config.json")
            absent = [name for name in names if not file(model / name)]
            need(not absent, "Offline translation " + code + ": " + ", ".join(absent) + ".")
        ovest_root = root / "app/src/main/assets/ovest-models/whisper-small-int8"
        ovest_names = ("manifest.json", "encoder.onnx", "decoder.onnx", "config.json",
                       "generation_config.json", "preprocessor_config.json", "tokenizer.json",
                       "LICENSE-OVEST-Whisper.txt")
        absent = [name for name in ovest_names if not file(ovest_root / name)]
        need(not absent, "Offline OVEST: " + ", ".join(absent) + ".")
        try:
            from verify_nexus_apk_models import public_course_assets
            public_course_assets(root / "app/src/main/assets")
        except (OSError, ValueError, KeyError) as e:
            missing.append("Exact independently authored public training sources: " + str(e))
        print("A signed update still requires the retained Nexus signer. No signing material was opened.")
    if missing:
        print("Missing local inputs:")
        print("\n".join("  - " + message for message in missing))
        return 2
    print("Local inputs are present. Exact runtime, asset and signer admission are still required.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
