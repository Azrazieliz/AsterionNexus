"""Fetch one immutable public-domain rendering reference for explicit CI QA.

Ordinary files and the native runtime have no network requirement. This host QA
step does not acquire training data or designate an owner-approved art source.
"""
import argparse
import hashlib
import json
import os
import tempfile
from pathlib import Path
from urllib.request import urlopen

COMMIT = "e124e8d8d7330a5372bc2b4d00d39a4a9d7997ea"
URL = f"https://raw.githubusercontent.com/KhronosGroup/glTF-Sample-Assets/{COMMIT}/Models/Lantern/glTF-Binary/Lantern.glb"
SHA256 = "a79458c4b02d695187a952f23a63b8bf278e7bc3d316a3c2a314f2d6974181f1"
SIZE = 9_564_264
LICENSE = f"https://github.com/KhronosGroup/glTF-Sample-Assets/blob/{COMMIT}/Models/Lantern/README.md"


def verify(path):
    with path.open("rb") as stream:
        actual = hashlib.file_digest(stream, "sha256").hexdigest()
    if path.stat().st_size != SIZE or actual != SHA256:
        raise ValueError("Pinned Lantern reference size or SHA-256 mismatch")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    target = args.output.resolve()
    target.parent.mkdir(parents=True, exist_ok=True)
    if not target.exists():
        with tempfile.TemporaryDirectory(prefix="asterion-reference-", dir=target.parent) as directory:
            staged = Path(directory) / "Lantern.glb"
            with urlopen(URL, timeout=30) as response, staged.open("xb") as stream:
                total = 0
                while chunk := response.read(1 << 20):
                    total += len(chunk)
                    if total > SIZE:
                        raise ValueError("Pinned reference exceeds expected extent")
                    stream.write(chunk)
                stream.flush()
                os.fsync(stream.fileno())
            verify(staged)
            # Atomic publication on this filesystem, without replacing an
            # unrelated concurrently created path.
            os.link(staged, target)
    verify(target)
    print(json.dumps({"file": str(target), "bytes": SIZE, "sha256": SHA256,
        "source": URL, "sourceCommit": COMMIT, "license": "CC0-1.0",
        "licenseEvidence": LICENSE, "purpose": "independent authored material/rendering QA",
        "trainingUse": False, "ownerAccepted": False}))


if __name__ == "__main__":
    main()
