#!/usr/bin/env python3
"""Stage the pinned, multilingual local OVEST speech model; no runtime network."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import tempfile
import urllib.request

REPO = "onnx-community/whisper-small"
REV = "36050c46d777d46dc4b5f43f6d90574fc38f8732"
UPSTREAM = "https://huggingface.co/openai/whisper-small"
UPSTREAM_REVISION = "973afd24965f72e36ca33b3055d56a652f456b4d"
FILES = {
    "encoder.onnx": ("onnx/encoder_model_quantized.onnx", 92326160, "a43a83f3c5361cd591cfa7c36f14b43cf7cb22f47a415cc14a8d557be800fa92"),
    "decoder.onnx": ("onnx/decoder_model_merged_quantized.onnx", 156750845, "ec07c3cbb64172c39791e26ee870a65ac22b458c36722bfe2776b3dbf741e0c9"),
    "config.json": ("config.json", 2227, "457854d452f17661e197d74aee12b8e74fb75ba30ebfaa7426d0d61ea1e08a18"),
    "generation_config.json": ("generation_config.json", 3893, "f538b28220c6a6d6f1af1458d4141cacb4ef4963df3de98a19490440c412ddf0"),
    "preprocessor_config.json": ("preprocessor_config.json", 339, "a6a76d28c93edb273669eb9e0b0636a2bddbb1272c3261e47b7ca6dfdbac1b8d"),
    "tokenizer.json": ("tokenizer.json", 2480466, "27fc476bfe7f17299480be2273fc0608e4d5a99aba2ab5dec5374b4482d1a566"),
}

def matches(path, size, sha):
    if not path.is_file() or path.stat().st_size != size:
        return False
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest() == sha

def stage_model(destination, name, source, size, sha, local_source=None):
    dest = destination / name
    if matches(dest, size, sha):
        return
    # A previous interrupted Windows promotion can have fully downloaded
    # and verified bytes. Recover them rather than downloading them again.
    for retained in destination.glob(".model-*"):
        if matches(retained, size, sha):
            os.replace(retained, dest)
            return
    tmp = None
    try:
        with tempfile.NamedTemporaryFile(dir=destination, prefix=".model-", delete=False) as handle:
            tmp = Path(handle.name)
            if local_source:
                with (local_source / Path(source).name).open("rb") as original:
                    shutil.copyfileobj(original, handle, 1024 * 1024)
            else:
                url = f"https://huggingface.co/{REPO}/resolve/{REV}/{source}"
                with urllib.request.urlopen(url, timeout=90) as original:
                    shutil.copyfileobj(original, handle, 1024 * 1024)
            handle.flush()
            os.fsync(handle.fileno())
        # Windows does not permit replacing or unlinking this open file.
        # Close the write handle before independent readback and promotion.
        if not matches(tmp, size, sha):
            raise ValueError(f"OVEST model artifact differs: {name}")
        os.replace(tmp, dest)
        tmp = None
    finally:
        if tmp is not None and not matches(tmp, size, sha):
            tmp.unlink(missing_ok=True)


def verified_license(source):
    # Git's Windows checkout can insert CRLF in an ordinary text file. Only
    # the exact upstream LF byte identity may enter the licensed APK asset.
    raw = source.read_bytes().replace(b"\r\n", b"\n")
    if len(raw) != 11358 or hashlib.sha256(raw).hexdigest() != "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30":
        raise ValueError("Upstream Apache-2.0 license text is missing or altered")
    return raw


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--destination", type=Path, default=Path("app/src/main/assets/ovest-models/whisper-small-int8"))
    parser.add_argument("--local-source", type=Path, help="Reuse exact already downloaded artifacts")
    args = parser.parse_args()
    args.destination.mkdir(parents=True, exist_ok=True)
    for name, (source, size, sha) in FILES.items():
        stage_model(args.destination, name, source, size, sha, args.local_source)
    # Only preparation's disposable temporaries remain here. Successful
    # full admission leaves no unverified input inside the APK asset tree.
    for stale in args.destination.glob(".model-*"):
        if stale.is_file() and not stale.is_symlink():
            stale.unlink()
    license_source = Path(__file__).with_name("LICENSE-OVEST-Whisper.txt")
    (args.destination / "LICENSE-OVEST-Whisper.txt").write_bytes(verified_license(license_source))
    manifest = {"schema": "nexus.ovest-local-model/1", "repository": REPO, "revision": REV,
                "upstream": UPSTREAM, "upstream_revision": UPSTREAM_REVISION,
                "upstream_license": "Apache-2.0", "precision": "int8",
                "artifacts": {n: {"bytes": y[1], "sha256": y[2]} for n, y in FILES.items()}}
    (args.destination / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print("Verified exact multilingual local OVEST model assets:", args.destination)

if __name__ == "__main__":
    main()
