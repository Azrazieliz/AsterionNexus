#!/usr/bin/env python3
"""Actual localized Artwork alpha/coherence repair on exact local CC0 PNGs.

No original imagery or model weights are shipped or fetched. The test
raster support is deliberately damaged from actual source pixels.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
SOURCES = (
    {"file": "glove.png", "authority": "Tjwood photograph; Ash Crow transparent extraction",
     "page": "https://commons.wikimedia.org/wiki/File:Disposable_nitrile_glove_with_transparent_background.png",
     "source": "https://upload.wikimedia.org/wikipedia/commons/a/a6/Disposable_nitrile_glove_with_transparent_background.png",
     "sha256": "0b3997d487e8dd84fe72922bd837b18d0d945b1bf838dc3360dd79348d4cf878", "license": "CC0-1.0"},
    {"file": "cells.png", "authority": "Sarbasst Braian", "page": "https://commons.wikimedia.org/wiki/File:Cells_025.png",
     "source": "https://upload.wikimedia.org/wikipedia/commons/0/0b/Cells_025.png",
     "sha256": "b8bbf0e020d2acda80492d04be82a186e4ea6b95b747b6d9eaef26a2c0c82777", "license": "CC0-1.0"},
)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--public-root", type=Path, required=True)
    parser.add_argument("--compiler-classpath", required=True)
    parser.add_argument("--runtime-classpath", required=True)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="nexus-coherence-actual-") as directory:
        out = Path(directory)
        rows = []
        for source in SOURCES:
            file = args.public_root / source["file"]
            assert hashlib.sha256(file.read_bytes()).hexdigest() == source["sha256"]
            with Image.open(file) as original:
                image = original.convert("RGBA")
                pixels = image.tobytes()
                name = source["file"] + ".rgba"
                (out / name).write_bytes(pixels)
                rows.append(dict(source, file=name, sourceSha256=source["sha256"],
                                 sha256=hashlib.sha256(pixels).hexdigest(),
                                 width=image.width, height=image.height))
        (out / "manifest.json").write_text(json.dumps(rows))
        classes = out / "classes"
        subprocess.run(["java", "-Xmx260m", "-cp", args.compiler_classpath,
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
                        "-classpath", args.runtime_classpath, "-d", str(classes),
                        str(ROOT / "app/src/main/java/com/asterion/nexus/NexusArtworkCoherence.kt"),
                        str(ROOT / "scripts/study_nexus_artwork_coherence_fixture.kt")], check=True)
        subprocess.run(["java", "-Xmx180m", "-XX:ActiveProcessorCount=2", "-cp",
                        f"{classes}:{args.runtime_classpath}", "com.asterion.nexus.NexusArtworkCoherenceStudy",
                        str(out)], check=True)


if __name__ == "__main__":
    main()
