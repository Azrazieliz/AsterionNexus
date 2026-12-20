#!/usr/bin/env python3
"""Stage retained model inputs without downloads or writes to the donor.

Pass the independently retained SHA-256 of a previous production APK
verification receipt. This does not admit a runtime or sign an APK. Continue
with the ordinary desktop preflight, Gradle and APK verification gates.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

F = "fusion/src/main/assets/"
A = "app/src/main/assets/"
ASSETS = {
    **{"assets/" + n: F + n for n in (
        "bundled_wd_vit_v3.zip", "bundled_ppocrv5_cjk.zip",
        "bundled_ppocrv5_korean.zip", "bundled_anime_person_v11_n.onnx")},
    **{"assets/" + n: A + n for n in (
        "yt_dlp-2026.10.26-py3-none-any.whl", "video-models/transnetv2.onnx",
        "video-models/transnetv2.json")},
    **{"assets/translation-models/" + lang + "/" + n:
       A + "translation-models/" + lang + "/" + n
       for lang in ("ja", "ko") for n in (
           "manifest.json", "encoder.onnx", "decoder.onnx", "source.spm",
           "target.spm", "vocab.json", "config.json")},
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def git_head(root):
    return subprocess.check_output(
        ["git", "-C", str(root), "rev-parse", "HEAD"], text=True, timeout=30
    ).strip()


def unique_fields(items):
    result = {}
    for key, value in items:
        require(key not in result, "The retained receipt has duplicate fields")
        result[key] = value
    return result


def contained(root, relative):
    file = root / relative
    require(file.resolve().is_relative_to(root) and not file.is_symlink(),
            "Asset escapes the approved root or is a link: " + relative)
    return file


def stage_assets(*, donor, checkout, receipt, receipt_sha, nexus_revision):
    donor = Path(donor).resolve(strict=True)
    checkout = Path(checkout).resolve(strict=True)
    require(donor.is_dir() and checkout.is_dir() and not (
        donor.is_relative_to(checkout) or checkout.is_relative_to(donor)
    ), "Donor and isolated checkout must be distinct and non-overlapping")
    require(bool(re.fullmatch(r"[a-f0-9]{64}", receipt_sha)),
            "An independently retained receipt digest is required")
    require(bool(re.fullmatch(r"[a-f0-9]{40}", nexus_revision)) and
            git_head(checkout) == nexus_revision, "Wrong Nexus checkout revision")

    with Path(receipt).open("rb") as stream:
        raw = stream.read(1024 * 1024 + 1)
    require(len(raw) <= 1024 * 1024 and hashlib.sha256(raw).hexdigest() == receipt_sha,
            "The retained receipt digest does not match")
    retained = json.loads(raw, object_pairs_hook=unique_fields)
    old_revision = retained.get("commit")
    require(isinstance(old_revision, str) and bool(re.fullmatch(r"[a-f0-9]{40}", old_revision))
            and git_head(donor) == old_revision, "The donor is not the exact verified release checkout")
    pins = retained.get("component_sha256")
    require(isinstance(pins, dict), "The receipt has no verified APK component digests")

    pending = []
    for name, relative in ASSETS.items():
        expected = pins.get(name)
        require(isinstance(expected, str) and bool(re.fullmatch(r"[a-f0-9]{64}", expected)),
                "Missing independent component digest: " + name)
        source, target = contained(donor, relative), contained(checkout, relative)
        require(source.is_file() and sha(source) == expected, "Donor bytes differ: " + name)
        if target.exists():
            require(target.is_file() and sha(target) == expected,
                    "Existing checkout asset differs; refusing to overwrite: " + name)
        else:
            pending.append((source, target, relative, expected))

    if not pending:
        return []
    with tempfile.TemporaryDirectory(prefix=".retained-nexus-", dir=checkout) as stage:
        staged = []
        for i, (source, target, relative, expected) in enumerate(pending):
            copy = Path(stage) / str(i)
            shutil.copyfile(source, copy)
            require(sha(copy) == expected, "Donor bytes changed during staging: " + relative)
            staged.append((copy, target, relative))
        require(git_head(checkout) == nexus_revision and git_head(donor) == old_revision,
                "Checkout or donor changed during asset verification")
        for copy, target, relative in staged:
            require(target == contained(checkout, relative), "Asset destination changed")
            target.parent.mkdir(parents=True, exist_ok=True)
            require(target == contained(checkout, relative), "Asset destination changed")
            # Atomic publication without replacing a pre-existing file. Stage
            # and target live on the same filesystem; no hard link to donor.
            os.link(copy, target)
    return [relative for _, _, relative, _ in pending]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--donor", type=Path, required=True)
    parser.add_argument("--checkout", type=Path, required=True)
    parser.add_argument("--receipt", type=Path, required=True)
    parser.add_argument("--receipt-sha", required=True)
    parser.add_argument("--nexus-revision", required=True)
    try:
        staged = stage_assets(**vars(parser.parse_args()))
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        parser.exit(2, f"Nexus asset staging stopped: {error}\n")
    print(f"Verified {len(ASSETS)} retained release inputs; populated {len(staged)} missing files.")
    print("Run the normal release preflight and APK admission. No runtime or signer was used.")


if __name__ == "__main__":
    main()
