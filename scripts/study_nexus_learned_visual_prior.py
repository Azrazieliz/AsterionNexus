#!/usr/bin/env python3
"""Exercise the actual Kotlin local-visual learner on pinned neutral originals.

This optional host study uses Pillow decoding and a whole-overview plus nine
native detail strata per work, with disjoint original author families.
No decoder/phone/creative-synthesis qualification or private media access.
The learner is compiled from production Kotlin, not reproduced in Python.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import subprocess
import tempfile
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets/asterion/neutral-visual"
MANIFEST_SHA = "bdad7589312e29e52a9afae207051b3184e64fb86387071ec39056ba84326f23"
# Optional independent publisher-held evaluation originals; these assets are
# not bundled, never enter coefficient/radius selection, and are not required
# by any application path. Exact received Met public rendition, not a claim
# of the complete museum master/painting native resolution.
EXTERNAL = (
    {"profile": "E01", "family": "Winslow Homer", "file": "homer.jpg",
     "sha256": "e932d2bb8eccaeede0f9ff050ae8c76d23f7d20f174e6993e771d756f35dfd2c",
     "source": "https://collectionapi.metmuseum.org/api/collection/v1/iiif/11121/2030417/main-image",
     "sourcePage": "https://www.metmuseum.org/art/collection/search/11121", "license": "Public Domain"},
    {"profile": "E02", "family": "Z3lvs", "file": "facade.jpg",
     "sha256": "280108407f7b71e204565e8de5a829037d93e2467e0d5a0ecb4cd6a080419d52",
     "source": "https://upload.wikimedia.org/wikipedia/commons/2/26/A_red_brick_facade%2C_Baltimore%2C_Maryland.jpg",
     "sourcePage": "https://commons.wikimedia.org/wiki/File:A_red_brick_facade,_Baltimore,_Maryland.jpg", "license": "CC0-1.0"},
)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def verified_original(row):
    chunks = []
    for part in row["parts"]:
        chunk = (ASSETS / part["file"]).read_bytes()
        assert len(chunk) == part["bytes"] and sha(chunk) == part["sha256"]
        chunks.append(chunk)
    raw = b"".join(chunks)
    assert len(raw) == row["bytes"] and sha(raw) == row["sha256"]
    return raw


def observations(raw):
    with Image.open(io.BytesIO(raw)) as opened:
        image = opened.convert("RGBA")
        w, h = image.size
        d = 256
        cw, ch = min(w, d) // 2 * 2, min(h, d) // 2 * 2
        positions = dict.fromkeys((round((w-cw)*x), round((h-ch)*y))
                                  for y in (0, .5, 1) for x in (0, .5, 1))
        for x, y in positions:
            yield ("whole-native" if w==cw and h==ch else "detail"), image.crop((x, y, x+cw, y+ch))
        if w > d or h > d:
            ratio = min(1., d/w, d/h)
            aw, ah = max(2, int(w*ratio)//2*2), max(2, int(h*ratio)//2*2)
            yield "overview", image.resize((aw, ah), Image.Resampling.LANCZOS)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compiler-classpath", required=True, help="Local Kotlin 2.x compiler and its dependencies")
    parser.add_argument("--runtime-classpath", required=True, help="Local Kotlin stdlib and org.json implementation")
    parser.add_argument("--external-public-root", type=Path,
                        help="Optional directory containing the exact independently licensed homer.jpg and facade.jpg; no retrieval or shipping")
    parser.add_argument("--fresh-cc0-root",type=Path,
                        help="Evaluate independent CC0 source families from the coherence study directly, in both profiles")
    parser.add_argument("--native-prepared-root",type=Path,
                        help="Optional fresh local CC0 derivatives actually prepared by check_neutral_visual_native_source.py")
    parser.add_argument("--native-prepared-report",type=Path,
                        help="Native exact source teacher JSONL receipts, with original and derivative pins")
    args = parser.parse_args()
    assert (args.native_prepared_root is None)==(args.native_prepared_report is None)
    manifest = (ASSETS / "manifest.json").read_bytes()
    assert sha(manifest) == MANIFEST_SHA
    files = json.loads(manifest)["files"]
    with tempfile.TemporaryDirectory(prefix="nexus-local-learned-visual-") as home:
        out = Path(home)
        rows = []
        for profile in ("E01", "E02"):
            selected = sorted((r for r in files if r["profile"] == profile), key=lambda r: r["sha256"])
            assert len({r["family"] for r in selected}) == len(selected) >= 4
            for i, row in enumerate(selected):
                group = {"profile": profile, "family": row["family"], "sha256": row["sha256"],
                         "role": ("construction" if i < len(selected)-2 else
                                  "development" if i == len(selected)-2 else "sealed"),
                         "images": []}
                for j, (scale, image) in enumerate(observations(verified_original(row))):
                    w, h = image.size
                    raw = image.tobytes()
                    name = f"{profile}-{i}-{j}.rgba"
                    (out / name).write_bytes(raw)
                    group["images"].append({"file": name, "w": w, "h": h, "scale": scale, "sha256": sha(raw)})
                rows.append(group)
        if args.external_public_root is not None:
            for index, row in enumerate(EXTERNAL):
                assert row["family"] not in {r["family"] for r in rows}
                assert row["sha256"] not in {r["sha256"] for r in rows}
                raw = (args.external_public_root / row["file"]).read_bytes()
                assert sha(raw) == row["sha256"]
                group = dict(row, role="external-held", images=[])
                for j, (scale, image) in enumerate(observations(raw)):
                    w, h = image.size
                    pixels = image.tobytes()
                    name = f"external-{index}-{j}.rgba"
                    (out / name).write_bytes(pixels)
                    group["images"].append({"file": name, "w": w, "h": h, "scale": scale, "sha256": sha(pixels)})
                rows.append(group)
        if args.fresh_cc0_root is not None:
            from study_nexus_artwork_coherence import SOURCES
            for profile in ("E01","E02"):
                for source in SOURCES:
                    assert source["authority"] not in {r["family"] for r in rows if r["profile"]==profile}
                    raw=(args.fresh_cc0_root/source["file"]).read_bytes()
                    assert sha(raw)==source["sha256"]
                    group=dict(profile=profile,family=source["authority"],sha256=source["sha256"],role="fresh-cc0-held",images=[])
                    for j,(scale,image) in enumerate(observations(raw)):
                        w,h=image.size;pixels=image.tobytes();name=f"fresh-cc0-{len(rows)}-{j}.rgba"
                        (out/name).write_bytes(pixels)
                        group["images"].append(dict(file=name,w=w,h=h,scale=scale,sha256=sha(pixels)))
                    rows.append(group)
        if args.native_prepared_root is not None:
            from study_nexus_artwork_coherence import SOURCES
            source_by_sha={r["sha256"]:r for r in SOURCES}
            receipts=[]
            for line in args.native_prepared_report.read_text().splitlines():
                if not line.startswith("{"):continue
                receipt=json.loads(line)
                if receipt.get("scope")=="actual-native-source-teacher-not-learned-creation" and receipt.get("localPreparedDerivative"):
                    receipts.append(receipt)
            assert len(receipts)==4
            for profile in ("E01","E02"):
                selected=[r for r in receipts if r["profile"]==profile]
                assert {r["scale"] for r in selected}=={"detail","overview"}
                assert len({r["sourceSha256"] for r in selected})==1
                source=source_by_sha[selected[0]["sourceSha256"]]
                assert source["authority"] not in {r["family"] for r in rows if r["profile"]==profile and r["role"]=="construction"}
                group=dict(profile=profile,family=source["authority"],sha256=source["sha256"],role="native-prepared-held",images=[])
                for receipt in selected:
                    filename=receipt["localPreparedDerivative"]
                    assert Path(filename).name==filename and filename==profile+"-"+receipt["scale"]+".rgba"
                    data=(args.native_prepared_root/filename).read_bytes()
                    c,h,w=receipt["validExtent"]
                    assert c==4 and len(data)==w*h*4 and sha(data)==receipt["preparedRgbaSha256"]
                    assert receipt["professionalCompetenceEstablished"] is False
                    name=f"native-held-{profile}-{receipt['scale']}.rgba"
                    (out/name).write_bytes(data)
                    group["images"].append(dict(file=name,w=w,h=h,scale=receipt["scale"],sha256=sha(data)))
                rows.append(group)
        (out / "manifest.json").write_text(json.dumps(rows), encoding="utf-8")
        classes = out / "classes"
        subprocess.run(["java", "-Xmx300m", "-cp", args.compiler_classpath,
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
                        "-classpath", args.runtime_classpath, "-d", str(classes),
                        str(ROOT / "app/src/main/java/com/asterion/nexus/NexusLearnedVisualPrior.kt"),
                        str(ROOT / "scripts/study_nexus_learned_visual_prior_fixture.kt")], check=True)
        subprocess.run(["java", "-Xmx192m", "-XX:ActiveProcessorCount=2", "-cp",
                        f"{classes}:{args.runtime_classpath}", "com.asterion.nexus.NexusLearnedVisualPriorStudy",
                        str(out)], check=True)


if __name__ == "__main__":
    main()
