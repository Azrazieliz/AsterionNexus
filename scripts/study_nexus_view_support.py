#!/usr/bin/env python3
"""Optional actual multi-view learned support study using locally supplied sources.

No media or learned weights are distributed. All source and archive identities
are pinned in study_nexus_view_support_sources.json. Research-only COIL, ALOI
and NORB inputs are used only for the isolated permitted research evaluation.
Official CC BY ABO sources remain local, with exact source URLs and credit.
The actual Kotlin learner is compiled and called; Python only decodes source
pixels and preserves camera/physical object group evidence. No target at
inference and no semantic identity or artistic/3D synthesis qualification.
"""
import argparse
import gzip
import hashlib
import io
import json
from pathlib import Path
import struct
import subprocess
import tarfile
import tempfile
import zipfile

import numpy as np
from PIL import Image
from scipy.spatial.distance import cdist

ROOT = Path(__file__).resolve().parents[1]
PINS = json.loads((ROOT / "scripts/study_nexus_view_support_sources.json").read_text())
SIDE = 48


def digest(data):
    return hashlib.sha256(data).hexdigest()


def exact_file(path, expected):
    sha = hashlib.sha256()
    with Path(path).open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            sha.update(chunk)
    if sha.hexdigest() != expected:
        raise ValueError(f"Unverified source identity: {path}")
    return path


def frame(out, prefix, family, key, image, original_sha):
    pixels = image.convert("RGBA")
    raw = pixels.resize((SIDE, SIDE), Image.Resampling.BOX).tobytes()
    thumb = np.asarray(pixels.convert("RGB").resize((8, 8), Image.Resampling.BOX),
                       dtype=np.float64).ravel() / 255.
    name = f"{prefix}-{family}-{key}.rgba"
    (out / name).write_bytes(raw)
    return {"id": str(key), "file": name, "sha256": digest(raw),
            "sourceSha256": original_sha}, thumb


def quarantine(groups, thumbnails, origins):
    """Independent source role quarantine based only on actual observations,
    never model scores, false positives, or desired held outcomes."""
    values = np.stack(thumbnails)
    excluded = set()
    for start in range(0, len(values), 128):
        d = cdist(values[start:start+128], values, "cityblock") / values.shape[1]
        a, b = np.where(d <= .005)
        for x, y in zip(a, b):
            i, j = start + int(x), int(y)
            if i < j and origins[i][0] != origins[j][0] and origins[i][1] != origins[j][1]:
                excluded.update((origins[i][0], origins[j][0]))
    print("Cross-role near-raster source families quarantined:", len(excluded), flush=True)
    return [g for i, g in enumerate(groups) if i not in excluded]


def coil(out, path):
    groups, thumbnails, origins = [], [], []
    ids = sorted(range(1, 101), key=lambda i: digest(("visual-shape-view-v1:"+str(i)).encode()))
    with zipfile.ZipFile(exact_file(path, PINS["coil"]["sha256"])) as archive:
        for index, obj in enumerate(ids):
            role = ("construction" if index < 48 else "calibration" if index < 60
                    else "development" if index < 80 else "sealed")
            group = {"role": role, "family": f"COIL-{obj}", "frames": [], "cases": []}
            for pose in range(0, 360, 15):
                original = archive.read(f"coil-100/obj{obj}__{pose}.png")
                with Image.open(io.BytesIO(original)) as image:
                    f, thumb = frame(out, "coil", obj, pose, image, digest(original))
                group["frames"].append(f)
                thumbnails.append(thumb)
                origins.append((index, role))
            for mid in range(0, 360, 30):
                for half in (15, 30, 45):
                    group["cases"].append([str((mid-half) % 360), str((mid+half) % 360), str(mid)])
            groups.append(group)
    return quarantine(groups, thumbnails, origins)


def aloi(out, path):
    groups = {}
    with tarfile.open(exact_file(path, PINS["aloi"]["sha256"])) as archive:
        for member in archive.getmembers():
            if not member.isfile() or not member.name.endswith(".png"):
                continue
            key, view = Path(member.name).stem.rsplit("_", 1)
            assert key.isdigit() and view in ("l", "c", "r")
            g = groups.setdefault(key, {"role": "external-aloi", "family": f"ALOI-{key}",
                                       "frames": [], "cases": [["l", "r", "c"]]})
            raw = archive.extractfile(member).read()
            with Image.open(io.BytesIO(raw)) as image:
                f, _ = frame(out, "aloi", key, view, image, digest(raw))
            g["frames"].append(f)
    return [g for g in groups.values() if len(g["frames"]) == 3]


def abo(out, path, expanded=False):
    pin = PINS["abo"]
    groups, thumbnails, origins = [], [], []
    sources = pin["initial"] + (pin["expandedConstructionCalibration"] if expanded else [])
    for i, row in enumerate(sources):
        assert len(row["spin"]) == 8 and row["spin"].isalnum()
        g = {"role": row["role"], "family": f"ABO-{row['spin']}", "frames": [],
             "cases": row["cases"]}
        by_id = {f["role"]: f for f in row["frames"]}
        for case in row["cases"]:
            left, right, middle = map(by_id.__getitem__, case)
            assert (int(middle["azimuth"]) - int(left["azimuth"])) % 72 == 6
            assert (int(right["azimuth"]) - int(middle["azimuth"])) % 72 == 6
            assert len({(f["width"], f["height"]) for f in (left, right, middle)}) == 1
        for source in row["frames"]:
            name = source["file"]
            assert Path(name).name == name and source["spin_id"] == row["spin"]
            file = Path(path) / name
            exact_file(file, source["sha256"])
            assert file.stat().st_size == source["bytes"]
            with Image.open(file) as image:
                assert image.size == (int(source["width"]), int(source["height"]))
                f, thumb = frame(out, "abo", row["spin"], source["role"], image, source["sha256"])
            g["frames"].append(f)
            thumbnails.append(thumb)
            origins.append((i, row["role"]))
        groups.append(g)
    return quarantine(groups, thumbnails, origins)


def norb(out, path):
    prefix = "smallnorb-5x01235x9x18x6x2x96x96-testing"

    def matrix(part):
        file = Path(path) / (prefix + "-" + part + ".mat.gz")
        f = gzip.open(exact_file(file, PINS["norb"]["files"][part]), "rb")
        magic, d = struct.unpack("<2I", f.read(8))
        dims = struct.unpack("<" + "I"*max(3, d), f.read(4*max(3, d)))[:d]
        return f, magic, dims

    f, magic, d = matrix("cat")
    with f:
        cat = np.frombuffer(f.read(), dtype="<i4")
    assert d == (24300,) and magic == 0x1e3d4c54
    f, magic, d = matrix("info")
    with f:
        meta = np.frombuffer(f.read(), dtype="<i4").reshape(d)
    assert d == (24300, 4)
    groups, selected = {}, {}
    for i, (c, row) in enumerate(zip(cat, meta)):
        inst, elev, azimuth, light = map(int, row)
        if elev not in (0, 4, 8) or light not in (0, 3) or azimuth % 2:
            continue
        family, key = f"NORB-{c}-{inst}", f"{elev}-{azimuth}-{light}"
        groups.setdefault(family, {"role": "external-norb", "family": family,
                                   "frames": [], "cases": []})
        selected[i] = family, key
    for g in groups.values():
        for elev in (0, 4, 8):
            for light in (0, 3):
                for mid in (0, 6, 12, 18, 24, 30):
                    g["cases"].append([f"{elev}-{(mid-4) % 36}-{light}",
                                       f"{elev}-{(mid+4) % 36}-{light}", f"{elev}-{mid}-{light}"])
    f, magic, d = matrix("dat")
    assert d == (24300, 2, 96, 96) and magic == 0x1e3d4c55
    with f:
        for i in range(d[0]):
            raw = f.read(2*96*96)
            assert len(raw) == 2*96*96
            if i not in selected:
                continue
            family, key = selected[i]
            pixels = raw[:96*96]
            im = Image.frombytes("L", (96, 96), pixels)
            observation, _ = frame(out, "norb", family, key, im, digest(pixels))
            groups[family]["frames"].append(observation)
    return list(groups.values())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compiler-classpath", required=True)
    parser.add_argument("--runtime-classpath", required=True)
    parser.add_argument("--study", required=True,
                        choices=("coil-aloi", "abo-initial", "abo-expanded", "abo-expanded-norb"))
    parser.add_argument("--coil", type=Path)
    parser.add_argument("--aloi", type=Path)
    parser.add_argument("--abo-root", type=Path)
    parser.add_argument("--norb-root", type=Path)
    parser.add_argument("--mode", choices=("local", "alignment", "auto"), default="local")
    parser.add_argument("--strict", action="store_true", help="Zero wrong support changes during independent calibration")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="nexus-local-view-support-study-") as directory:
        out = Path(directory)
        if args.study == "coil-aloi":
            if args.coil is None or args.aloi is None:
                parser.error("Supply exact local research archives --coil and --aloi")
            groups = coil(out, args.coil) + aloi(out, args.aloi)
        else:
            if args.abo_root is None:
                parser.error("Supply exact local official source files via --abo-root")
            groups = abo(out, args.abo_root, args.study != "abo-initial")
            if args.study == "abo-expanded-norb":
                if args.norb_root is None:
                    parser.error("Supply exact official held research files via --norb-root")
                groups += norb(out, args.norb_root)
        (out / "manifest.json").write_text(json.dumps(groups))
        classes = out / "classes"
        subprocess.run(["java", "-Xmx360m", "-cp", args.compiler_classpath,
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
                        "-classpath", args.runtime_classpath, "-d", str(classes),
                        str(ROOT / "app/src/main/java/com/asterion/nexus/NexusLearnedVisualPrior.kt"),
                        str(ROOT / "app/src/main/java/com/asterion/nexus/NexusLearnedViewSupport.kt"),
                        str(ROOT / "scripts/study_nexus_view_support_fixture.kt")], check=True)
        subprocess.run(["java", "-Xmx240m", "-XX:ActiveProcessorCount=2", "-cp",
                        f"{classes}:{args.runtime_classpath}", "com.asterion.nexus.NexusViewSupportStudy",
                        str(out), args.mode, "strict" if args.strict else "net"], check=True)


if __name__ == "__main__":
    main()
