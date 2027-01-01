#!/usr/bin/env python3
"""Optional offline host study, not phone/Library or trained-E08 acceptance.

Requires locally installed sklearn/scipy/numpy and cached locked Rust crates;
no dependency is added to Nexus, nothing is downloaded or bundled. Run:
    python scripts/study_nexus_e08_digits.py
Or compare exact serving source against a local Git revision containing the
same weak-semantic image-scope model:
    python scripts/study_nexus_e08_digits.py --baseline REV --benchmark-only
Raw data, generated harness and JSON evidence stay outside the repository.
The UCI test partition supplied by sklearn has no individual writer IDs;
exact/near-raster custody is split, but writer independence is NOT known.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

REPO = Path(__file__).resolve().parents[1]
NATIVE = Path("vendor/asterion-format/native")
EXPECTED_DATA = "09f66e6debdee2cd2b5ae59e0d6abbb73fc2b0e0185d2e1957e9ebb51e23aa22"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def extract_local_digits(out):
    # load_digits uses sklearn's bundled local digits.csv.gz, not a fetcher.
    import numpy as np
    import sklearn
    import sklearn.datasets
    from sklearn.datasets import load_digits
    from scipy.spatial.distance import pdist, squareform
    dataset = load_digits()
    pixels = dataset.images.astype(np.uint8).reshape(-1, 64)
    assert pixels.shape == (1797, 64) and pixels.max() <= 16
    labels = dataset.target
    distance = squareform(pdist(pixels.astype(np.float32), "sqeuclidean"))
    parent = list(range(len(pixels)))

    def root(i):
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i

    # Conservatively group <=1 grayscale RMS-unit raster neighbours BEFORE
    # any split. The Rust study additionally groups exact encoded features,
    # discards inconsistent group labels, and votes once per group. No
    # invented artist or publisher identifiers and no random seed search.
    for i, j in zip(*np.where(np.triu(distance <= 64, 1))):
        a, b = root(int(i)), root(int(j))
        if a != b:
            parent[max(a, b)] = min(a, b)
    data = [{"index": i, "pixels": row.tolist(), "label": int(label),
             "source": sha(bytes(row)),
             "nearGroup": sha(b"near-raster-group/1" + bytes(pixels[root(i)]))}
            for i, (row, label) in enumerate(zip(pixels, labels))]
    path = out / "digits-study-data.json"
    path.write_text(json.dumps(data, separators=(",", ":")), encoding="utf-8")
    local = Path(sklearn.datasets.__file__).parent / "data/digits.csv.gz"
    digest = sha(local.read_bytes()) if local.is_file() else None
    if digest != EXPECTED_DATA:
        print("Bundled dataset digest differs from the measured sklearn 1.8.0 source; do not assume identical results.")
    return {"sklearn_version": sklearn.__version__, "bundled_dataset_sha256": digest,
            "export_sha256": sha(path.read_bytes()), "raster_count": len(data),
            "pixel_near_groups": len({d["nearGroup"] for d in data}),
            "writer_ids_available": False}


def make_harness(out, baseline):
    # Exact current production modules, not a reimplementation of semantic
    # learning. The minimal host crate copies the shared checked methods
    # from source to avoid linking the entire Android/native runtime. The
    # unused acceleration State field is the one inert stub; no acquired
    # encoder, signing, Android device, or GPU/NPU execution is represented.
    src = REPO / NATIVE / "src"
    inference = (src / "owned_inference.rs").read_text()
    checked = inference[inference.index("#[derive(Clone, Debug)]\npub struct Tensor"):
                        inference.index("/// A capability-mediated immutable parameter reader.")]
    operative = (src / "operative/mod.rs").read_text()
    canonical = operative[operative.index("pub fn canonical"):
                          operative.index("/// Bound only the peak temporary canonical writer state.")]
    program = (src / "native_program.rs").read_text()
    tree_meter = program[program.index("const VALUE_BYTES:u64"):
                         program.index("struct Memory{")]
    lib = ('pub type Result<T> = std::result::Result<T, Box<dyn std::error::Error>>;\n'
           'mod native_acceleration { #[derive(Default)] pub struct State; }\n'
           'mod owned_inference { use crate::Result; use std::sync::atomic::{AtomicBool, Ordering};\n'
           + checked + '\n}\nmod operative { use crate::Result;use serde_json::Value;'
           'use std::collections::BTreeMap;use unicode_normalization::UnicodeNormalization;\n'
           + canonical + '\n}\nmod native_program { use crate::Result;use serde_json::Value;\n'
           + tree_meter + '\n}\n#[path=' + json.dumps(str(src / "native_ordinary_motifs.rs"))
           + '] mod native_ordinary_motifs;\n#[cfg(test)] mod digits_study;\n')
    if baseline:
        saved = out / "baseline"
        saved.mkdir()
        for name in ("native_ordinary_motifs.rs", "native_ordinary_spatial.rs"):
            path = NATIVE / "src" / name
            raw = subprocess.check_output(["git", "show", f"{baseline}:{path.as_posix()}"], cwd=REPO)
            (saved / name).write_bytes(raw)
        lib += ('#[cfg(all(test,feature="baseline"))] #[path="../baseline/native_ordinary_motifs.rs"] '
                'mod baseline_ordinary;\n')
    (out / "src").mkdir()
    (out / "src/lib.rs").write_text(lib, encoding="utf-8")
    shutil.copyfile(REPO / "scripts/study_nexus_e08_digits_fixture.rs", out / "src/digits_study.rs")
    (out / "Cargo.toml").write_text('''[package]
name="e08-exact-module-fixture"
version="0.1.0"
edition="2021"
[features]
baseline=[]
[dependencies]
serde_json={version="1",features=["float_roundtrip"]}
sha2="0.10"
image={version="=0.25.9", default-features=false, features=["png"]}
unicode-normalization="0.1"
''', encoding="utf-8")
    # Cargo can prune unneeded packages while preserving locked cached versions.
    shutil.copyfile(REPO / NATIVE / "Cargo.lock", out / "Cargo.lock")
    return {"source_module_sha256": sha((src / "native_ordinary_motifs.rs").read_bytes()),
            "spatial_module_sha256": sha((src / "native_ordinary_spatial.rs").read_bytes()),
            "production_lock_sha256": sha((REPO / NATIVE / "Cargo.lock").read_bytes()),
            "baseline_module_sha256": sha((out / "baseline/native_ordinary_motifs.rs").read_bytes()) if baseline else None,
            "split": "SHA256 digits-real-source-group/1 + nearGroup, external digits-independent-test/1 modulus 5; remaining native e08-weak-held/1 modulus 4",
            "features": "frozen mean-centered real 8x8 grayscale pixels, one whole-image 64-value native projection; no model-specific digit features"}


def run_test(out, test, baseline=False):
    command = ["cargo", "test", "--offline", "--lib"]
    if baseline:
        command += ["--features", "baseline"]
    command += [test, "--", "--nocapture"]
    environment = os.environ.copy()
    environment.setdefault("CARGO_BUILD_JOBS", "2")
    environment.setdefault("CARGO_PROFILE_TEST_DEBUG", "0")
    subprocess.run(command, cwd=out, env=environment, check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, help="new or empty directory outside this repository")
    parser.add_argument("--baseline", help="local git revision to compare exact serving output/timing")
    parser.add_argument("--benchmark-only", action="store_true", help="skip the complete ten-concept study; requires --baseline")
    args = parser.parse_args()
    if args.benchmark_only and not args.baseline:
        parser.error("--benchmark-only requires --baseline")
    out = args.output.resolve() if args.output else Path(tempfile.mkdtemp(prefix="nexus-e08-digits-"))
    if out.is_relative_to(REPO) or (out.exists() and any(out.iterdir())):
        parser.error("choose a new or empty output directory outside the repository")
    out.mkdir(parents=True, exist_ok=True)
    print("Study workspace:", out, flush=True)
    manifest = extract_local_digits(out) | make_harness(out, args.baseline)
    (out / "study-manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    if not args.benchmark_only:
        run_test(out, "actual_handwritten_digit_image_study")
    if args.baseline:
        run_test(out, "exact_real_digit_query_benchmark_before_after_custody_cache", baseline=True)
    for name in ("digits-study-result.json", "digits-study-benchmark.json"):
        path = out / name
        if path.is_file():
            print(name, "SHA256", sha(path.read_bytes()), flush=True)


if __name__ == "__main__":
    main()
