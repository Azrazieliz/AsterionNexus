#!/usr/bin/env python3
"""Independent intensity/opponent-color reconstruction experiment.

Fit and select within the exact existing neutral construction families.
Assess sealed and development originals plus two additional independently
authored CC0 source families, never fitted or used to tune the challenger.
The failed challenger is isolated in a reproducible scratch source patch.
It is never compiled into the app. No production artwork or general semantic
competence is implied. The production baseline stays byte-identical.
"""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
from study_nexus_learned_visual_prior import ASSETS, MANIFEST_SHA, ROOT, sha, verified_original, observations
from study_nexus_artwork_coherence import SOURCES


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--public-root", type=Path, required=True)
    parser.add_argument("--compiler-classpath", required=True)
    parser.add_argument("--runtime-classpath", required=True)
    args = parser.parse_args()
    manifest = (ASSETS / "manifest.json").read_bytes()
    assert sha(manifest) == MANIFEST_SHA
    files = json.loads(manifest)["files"]
    with tempfile.TemporaryDirectory(prefix="nexus-chromatic-study-") as directory:
        out = Path(directory)
        rows = []

        def add(profile, family, source_sha, role, raw):
            assert source_sha == sha(raw)
            row = dict(profile=profile, family=family, sha256=source_sha, role=role, images=[])
            for j, (scale, image) in enumerate(observations(raw)):
                data = image.tobytes()
                name = f"pixels-{len(rows)}-{j}.rgba"
                (out / name).write_bytes(data)
                row["images"].append(dict(file=name, w=image.width, h=image.height, sha256=sha(data), scale=scale))
            rows.append(row)

        for profile in ("E01", "E02"):
            selected = sorted((r for r in files if r["profile"] == profile), key=lambda r: r["sha256"])
            assert len({r["family"] for r in selected}) == len(selected) >= 4
            for i, row in enumerate(selected):
                role = "construction" if i < len(selected)-2 else "development" if i == len(selected)-2 else "sealed"
                add(profile, row["family"], row["sha256"], role, verified_original(row))
            # Both independent sources exercise both learned profiles; no
            # after-evaluation assignment to the more favorable profile.
            for source in SOURCES:
                assert source["authority"] not in {r["family"] for r in selected}
                add(profile, source["authority"], source["sha256"], "fresh-held", (args.public_root / source["file"]).read_bytes())
        (out / "manifest.json").write_text(json.dumps(rows))
        relative = Path("app/src/main/java/com/asterion/nexus/NexusLearnedVisualPrior.kt")
        baseline = (ROOT / relative).read_bytes()
        assert sha(baseline) == "de1dbe300ed0fac639eab0b2de9c410ed3e2e95640a6b9016ba91e15003cb579", "Baseline source differs from the measured experiment"
        candidate = out / relative
        candidate.parent.mkdir(parents=True)
        candidate.write_bytes(baseline)
        subprocess.run(["patch", "--batch", "--forward", "-p1", "-i",
                        str(ROOT / "scripts/study_nexus_chromatic_visual_prior.patch")], cwd=out, check=True)
        classes = out / "classes"
        subprocess.run(["java", "-Xmx260m", "-cp", args.compiler_classpath,
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
                        "-classpath", args.runtime_classpath, "-d", str(classes),
                        str(candidate),
                        str(ROOT / "app/src/main/java/com/asterion/nexus/NexusCorpusProtocol.kt"),
                        str(ROOT / "scripts/study_nexus_chromatic_visual_prior_fixture.kt")], check=True)
        subprocess.run(["java", "-Xmx192m", "-XX:ActiveProcessorCount=2", "-cp", f"{classes}:{args.runtime_classpath}",
                        "com.asterion.nexus.NexusChromaticVisualPriorStudy", str(out)], check=True)


if __name__ == "__main__":
    main()
